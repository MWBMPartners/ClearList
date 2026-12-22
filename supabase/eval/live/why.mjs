// Why a run went wrong, cause by cause, for whoever fixes it: why.mjs --images <folder> --out <run folder>. It prints titles of made-up pictures.
import { readFile } from "node:fs/promises"; import { join } from "node:path";
import { judge } from "./report.mjs"; import { loadFolder } from "./cases.mjs"; import { readRecords } from "./run.mjs"; import { readAccounts } from "./world.mjs";
const flagOf=(k)=>process.argv[process.argv.indexOf(`--${k}`)+1]; const inn=flagOf("images"), out=flagOf("out");
const accounts=JSON.parse(await readFile(join(inn,"accounts.json"),"utf8")); const names=Object.fromEntries(accounts.people[0].lists.map(l=>[l.key,l.name]));
const cases=await loadFolder(inn,readAccounts(accounts)), rec=await readRecords(join(out,"records.jsonl"));
const J=cases.map(c=>[c,judge(c,rec.get(c.id)),rec.get(c.id)]);
const tally=(xs)=>{const m={};for(const x of xs)m[x]=(m[x]??0)+1;return Object.entries(m).sort((a,b)=>b[1]-a[1]);};
console.log("INVENTED",tally(J.flatMap(([,j])=>[...new Set(j.invented)])));
console.log("PERSONAL",J.filter(([,j])=>j.personal).map(([c,,r])=>[c.id,c.private,r.calls.map(x=>x.sent)]).map(x=>JSON.stringify(x)));
console.log("UNREADABLE wrong", J.filter(([c,j])=>c.expected.abstain&&!j.read).map(([c,,r])=>c.id+":"+(JSON.parse(r.raw).subjects.map(s=>s.title).join("/"))).join(" | "));
console.log("\nFILING");for(const [c,j,r] of J) if(j.first===false||j.asked===false){const s=JSON.parse(r.raw).subjects[0];console.log(c.id,JSON.stringify(s?.title),"|",s?.type,"|",(s?.concepts??[]).slice(0,5).join(","),"=> want",c.expected.list.ids.map(i=>names[i]).join("/")+(c.expected.list.ask?" (ask)":""),"; got",r.filing?.chosen?"CHOSE":"",(r.filing?.offered??[]).slice(0,3).map(i=>names[i]).join("/"));}
