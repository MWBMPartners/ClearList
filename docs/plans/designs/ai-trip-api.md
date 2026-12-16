# Trip AI API (implementation contract)

POST `/functions/v1/trip-ai`, bearer authenticated, JSON `{op,tripId,...}`. IDs are lowercase UUIDs, times UTC ISO strings, days YYYY-MM-DD. Server errors `{error,code}`.

All successful calls return `{tripId,available,ownerId,canManage,adminIds,alwaysAllow,members,suggestions,run,questions?}`. `members:[{id,name,role}]`; `run:null|{id,status,error,scope}`; status questions/generating/ready/failed/cancelled. `scope:{listIds:[uuid],days:[date]}`. `questions:[{id,title,options:[{id,label}]}]`.

Suggestion: `{id,revision,listId,name,dayDate,startAt,endAt,zone,place,reason,travelMinutes,travelMode,needsChecking,status,pollOpen,interested,notInterested,myVote,acceptedItemId}`. Nullable: dayDate,startAt,endAt,place,travelMinutes,myVote,acceptedItemId. Place `{name,address?,lat,lng,tz}`. travelMode walk/drive/transit; status suggested/accepted/discarded/superseded; myVote yes/no/null. Optional source/sourceCheckedAt.

Operations:
- state
- consent `{mode:'once'|'always'|'revoke'}` (new session ID in run.id)
- questions `{runId,scope}`
- generate `{runId,preferences,replaceIds?:[uuid]}`
- cancel `{runId}`
- decide `{suggestionId,revision,action:'accept'|'discard'|'restore'}`
- decideMany `{items:[{suggestionId,revision}],action:'accept'|'discard'}`
- edit `{suggestionId,revision,changes:{name?,dayDate?,startAt?,endAt?,listId?,travelMode?}}`
- poll `{suggestionId,revision,open:boolean}`
- vote `{suggestionId,revision,value:'yes'|'no'|null}`
- admin `{memberId,enabled:boolean}`
- transfer `{memberId}`

Preferences: `{interests:[string],transport:['walk'|'car'|'taxi'|'transit'],pace:'relaxed'|'balanced'|'busy',budget:'low'|'medium'|'high',startHour:integer,endHour:integer,maxWalkMinutes:integer,avoid:[string]}`. Interest IDs: food,culture,history,nature,shopping,nightlife,relaxation. Avoid IDs: crowds,nightlife,strenuous,expensive,long_walks. No user free text. Questions select from this controlled taxonomy.

## Local-only trips

For a trip absent from the server, state/consent/questions/generate accept `localSnapshot:{nodes,plans}`. Nodes: `{id,parentId:null|uuid,name,startDate:null|date,endDate:null|date,zone,place:null|Place}`. Plans: `{id,listId,name,dayDate:null|date,startAt:null|UTC,endAt:null|UTC,durationMinutes:null|integer,place:null|Place,travelMode:'walk'|'drive'|'transit'}`. Maximum 50 nodes, 500 plans, 31 days. Root node id must equal tripId and parentId null; all others belong to it. No notes, booking references, members, bills or attachments.

Example: `{"op":"state","tripId":"00000000-0000-4000-8000-000000000010","localSnapshot":{"nodes":[{"id":"00000000-0000-4000-8000-000000000010","parentId":null,"name":"Paris","startDate":"2027-03-01","endDate":"2027-03-03","zone":"Europe/Paris","place":null}],"plans":[]}}`.

Local snapshots never create ordinary lists or enable sharing. Local drafts are account-scoped server planning records; accepted local proposals return acceptedItemId for the client to insert once through its existing local plan writer (without reflow). Decisions/edit requests on local trips should also include the current localSnapshot to revalidate. Only the local session account can access them. Existing server trips never accept a client snapshot as authoritative.

Generation is explicit and online. Permission/consent checks occur on each stage. `available` controls new generation only; reading existing drafts and decisions remains possible when generation is disabled.
