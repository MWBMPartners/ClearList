/** Shared planning boundaries. No model output may select permissions or write an item. */
export type Place = {name:string; address?:string;lat:number;lng:number;tz:string};
export type Plan = {id:string;listId:string;name:string;dayDate:string|null;startAt:string|null;endAt:string|null;durationMinutes:number|null;place:Place|null;travelMode:string};
export type Node = {id:string;parentId:string|null;name:string;startDate:string|null;endDate:string|null;zone:string;place:Place|null};
export type Snapshot = {nodes:Node[];plans:Plan[]};
export type Preferences = {interests:string[];transport:string[];pace:string;budget:string;startHour:number;endHour:number;maxWalkMinutes:number;avoid:string[]};
export type Suggestion = Record<string,unknown> & {id:string;listId:string;name:string;dayDate:string|null;startAt:string|null;endAt:string|null;zone:string;place:Place|null;travelMode:string};
export const INTERESTS = ['food','culture','history','nature','shopping','nightlife','relaxation'];
export const AVOID = ['crowds','nightlife','strenuous','expensive','long_walks'];
export const UUID=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
export const DAY=/^\d{4}-\d{2}-\d{2}$/;
export function check(ok:unknown, message='invalid_request'):asserts ok {if(!ok) throw new Error(message);}
export function object(v:unknown):Record<string,any> {check(v!==null&&typeof v==='object'&&!Array.isArray(v));return v as Record<string,any>;}
function text(v:unknown,max=200):string {check(typeof v==='string'&&v.trim().length>0&&v.length<=max);return v;}
function date(v:unknown):string|null {if(v==null)return null;check(typeof v==='string'&&DAY.test(v)&&new Date(v).toISOString().slice(0,10)===v);return v;}
function instant(v:unknown):string|null {if(v==null)return null;check(typeof v==='string'&&Number.isFinite(Date.parse(v)));return new Date(v).toISOString();}
export function place(v:unknown):Place|null {if(v==null)return null;const p=object(v);check(Number.isFinite(p.lat)&&Math.abs(p.lat)<=90&&Number.isFinite(p.lng)&&Math.abs(p.lng)<=180);new Intl.DateTimeFormat('en',{timeZone:p.tz});return {name:text(p.name),...(typeof p.address==='string'?{address:text(p.address,500)}:{}),lat:p.lat,lng:p.lng,tz:p.tz};}
/** Copy only the allowlisted fields; notes/references/unknown fields never reach the provider. */
export function snapshot(v:unknown,tripId:string):Snapshot {
 const x=object(v);check(Array.isArray(x.nodes)&&x.nodes.length>0&&x.nodes.length<=50&&Array.isArray(x.plans)&&x.plans.length<=500);
 const nodes:Node[]=x.nodes.map((v:unknown)=>{const n=object(v);check(UUID.test(n.id));new Intl.DateTimeFormat('en',{timeZone:n.zone});return {id:n.id,parentId:n.parentId??null,name:text(n.name),startDate:date(n.startDate),endDate:date(n.endDate),zone:n.zone,place:place(n.place)};});
 check(new Set(nodes.map(n=>n.id)).size===nodes.length&&nodes.filter(n=>n.parentId===null).length===1&&nodes.some(n=>n.id===tripId&&n.parentId===null));
 for(const n of nodes){let cur=n;const seen=new Set<string>();while(cur.parentId){check(!seen.has(cur.id));seen.add(cur.id);const p=nodes.find(x=>x.id===cur.parentId);check(p);cur=p;}check(cur.id===tripId);if(n.startDate&&n.endDate)check(n.startDate<=n.endDate);}
 const plans:Plan[]=x.plans.map((v:unknown)=>{const p=object(v);check(UUID.test(p.id)&&nodes.some(n=>n.id===p.listId));const startAt=instant(p.startAt),endAt=instant(p.endAt);check(!endAt||(startAt&&endAt>=startAt));check(p.durationMinutes==null||(Number.isInteger(p.durationMinutes)&&p.durationMinutes>0&&p.durationMinutes<=10080));return {id:p.id,listId:p.listId,name:text(p.name,500),dayDate:date(p.dayDate),startAt,endAt,durationMinutes:p.durationMinutes??null,place:place(p.place),travelMode:['walk','drive','transit'].includes(p.travelMode)?p.travelMode:'walk'};});
 return {nodes,plans};
}
export function preferences(v:unknown):Preferences {
 const p=object(v);for(const [key,allowed] of [['interests',INTERESTS],['transport',['walk','car','taxi','transit']],['avoid',AVOID]] as const)check(Array.isArray(p[key])&&p[key].length<=allowed.length&&p[key].every((x:unknown)=>typeof x==='string'&&(allowed as readonly string[]).includes(x)));
 check(p.transport.length>0&&['relaxed','balanced','busy'].includes(p.pace)&&['low','medium','high'].includes(p.budget));
 check(Number.isInteger(p.startHour)&&p.startHour>=5&&p.startHour<=20&&Number.isInteger(p.endHour)&&p.endHour>p.startHour&&p.endHour<=23&&Number.isInteger(p.maxWalkMinutes)&&p.maxWalkMinutes>=5&&p.maxWalkMinutes<=240);
 return {interests:p.interests,transport:p.transport,pace:p.pace,budget:p.budget,startHour:p.startHour,endHour:p.endHour,maxWalkMinutes:p.maxWalkMinutes,avoid:p.avoid};
}
export type Scope={listIds:string[];days:string[]};
export function scope(v:unknown,s:Snapshot):Scope {const x=object(v);check(Array.isArray(x.listIds)&&Array.isArray(x.days)&&x.days.length<=31&&x.listIds.length<=50);check(x.listIds.every((id:unknown)=>s.nodes.some(n=>n.id===id)));x.days.forEach(date);return {listIds:x.listIds,days:x.days};}
export function localTime(day:string,hour:number,zone:string):number {
 const target=Date.parse(`${day}T${String(hour).padStart(2,'0')}:00:00Z`);let at=target;
 const f=new Intl.DateTimeFormat('en-CA',{timeZone:zone,year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hourCycle:'h23'});
 for(let i=0;i<3;i++){const p=Object.fromEntries(f.formatToParts(at).map(x=>[x.type,x.value]));const actual=Date.parse(`${p.year}-${p.month}-${p.day}T${p.hour}:${p.minute}:${p.second}Z`);at+=target-actual;}return at;
}
export type Route=(from:Place,to:Place,mode:string,departure:string)=>Promise<number|null>;
const end=(p:Plan)=>p.endAt?Date.parse(p.endAt):p.startAt?Date.parse(p.startAt)+(p.durationMinutes??60)*60000:0;
/** Every fit checks both fixed neighbours. No straight-line or zero-minute fallback. */
export async function fits(s:Snapshot,p:Suggestion,route:Route):Promise<boolean> {
 if(!p.startAt||!p.endAt)return true;
 const start=Date.parse(p.startAt),finish=Date.parse(p.endAt);if(!Number.isFinite(start)||finish<=start||finish-start>8*3600000)return false;
 const node=s.nodes.find(n=>n.id===p.listId);if(!node||!p.dayDate||!node.startDate||p.dayDate<node.startDate||p.dayDate>(node.endDate??node.startDate))return false;
 if(new Intl.DateTimeFormat('en-CA',{timeZone:node.zone,year:'numeric',month:'2-digit',day:'2-digit'}).format(start)!==p.dayDate)return false;
 const fixed=s.plans.filter(x=>x.startAt).sort((a,b)=>Date.parse(a.startAt!)-Date.parse(b.startAt!));
 if(fixed.some(x=>Date.parse(x.startAt!)<finish&&end(x)>start))return false;
 const prev=fixed.filter(x=>end(x)<=start).at(-1),next=fixed.find(x=>Date.parse(x.startAt!)>=finish);
 for(const [a,b,available,departure] of [[prev?.place??node.place,p.place,prev?(start-end(prev))/60000:null,prev?new Date(end(prev)).toISOString():p.startAt],[p.place,next?.place??node.place,next?(Date.parse(next.startAt!)-finish)/60000:null,p.endAt]] as const){
  if(!a||!b)return false;const minutes=await route(a,b,p.travelMode,departure);if(minutes===null||!Number.isFinite(minutes)||minutes<0||(available!==null&&minutes+10>available))return false;
 }
 return true;
}
export async function schedule(candidates:unknown,s:Snapshot,selected:Scope,p:Preferences,resolve:(q:string)=>Promise<Place|null>,route:Route):Promise<Suggestion[]> {
 check(Array.isArray(candidates)&&candidates.length<=24,'invalid_provider_response');const out:Suggestion[]=[];const working:Snapshot={nodes:s.nodes,plans:[...s.plans]};
 const modes=p.transport.includes('car')?'drive':p.transport.includes('taxi')?'drive':p.transport.includes('transit')?'transit':'walk';
 for(const raw of candidates){const c=object(raw);check(Number.isInteger(c.node)&&c.node>=0&&c.node<s.nodes.length&&Number.isInteger(c.durationMinutes)&&c.durationMinutes>=15&&c.durationMinutes<=240,'invalid_provider_response');const node=s.nodes[c.node];if(selected.listIds.length&&!selected.listIds.includes(node.id))continue;
  const name=text(c.name),query=text(c.query,300),reason=text(c.reason,500);if(working.plans.some(x=>x.name.toLowerCase()===name.toLowerCase()))continue;
  const loc=await resolve(`${query}, ${node.place?.name??node.name}`);if(loc&&working.plans.some(x=>x.place&&x.place.name.toLowerCase()===loc.name.toLowerCase()))continue;
  const draft:Suggestion={id:crypto.randomUUID(),listId:node.id,name,dayDate:null,startAt:null,endAt:null,zone:node.zone,place:loc,reason,travelMinutes:null,travelMode:modes,needsChecking:true,source:'Apple Maps; opening hours and availability need checking',sourceCheckedAt:new Date().toISOString()};
  if(loc&&node.startDate){let day=node.startDate;for(let d=0;d<31&&day<=(node.endDate??node.startDate)&&!draft.startAt;d++,day=new Date(Date.parse(day)+86400000).toISOString().slice(0,10)){
   if(selected.days.length&&!selected.days.includes(day))continue;const count=out.filter(x=>x.dayDate===day&&x.listId===node.id).length;if(count>=({relaxed:2,balanced:3,busy:4}[p.pace]??3))continue;
   for(let at=localTime(day,p.startHour,node.zone);at+c.durationMinutes*60000<=localTime(day,p.endHour,node.zone);at+=30*60000){draft.dayDate=day;draft.startAt=new Date(at).toISOString();draft.endAt=new Date(at+c.durationMinutes*60000).toISOString();if(await fits(working,draft,route)){const travel=node.place?await route(node.place,loc,modes,draft.startAt):null;if(modes==='walk'&&(travel===null||travel*2>p.maxWalkMinutes)){draft.startAt=null;continue;}draft.travelMinutes=travel;break;}draft.startAt=null;}
  }}
  if(!draft.startAt){draft.endAt=null;draft.dayDate=null;}else working.plans.push({...draft,durationMinutes:c.durationMinutes} as Plan);
  out.push(draft);
 }
 return out;
}
