# Forge War v1 API
Same origin. JSON. All times numeric Unix epoch ms. UTF-8. Errors HTTP 4xx {"detail":"Korean text"}.
POST /api/login {code, name?} → {token,name,role,expires}. Only the code authenticates. Nicknames are optional, free-form and not unique. Omitted display defaults to 길드원. A shared guild code gives member access. Separate officer codes and the administrator code grant their respective roles regardless of display name. No enrollment form. GET /api/me → {name,role,expires,active}. POST /api/logout {} revokes the bearer token. Use Authorization: Bearer <token> for authenticated HTTP.
WS /ws onopen send {type:"auth",token,tx:false,rx:true} (tx sender, rx receiver, independent). Server sends {type:"hello",name,role,serverAt,config,history:[[at,left,right],...]} then state. Reconnect reset seq, repeat auth, after invalid session close 4401. {type:"role",role} and {type:"config",config} on change. Client toggles {type:"mode",tx,rx}. Sequence strictly increasing int per socket for score & command together, starting at 1 (gaps allowed).
Client {type:"ping",at:clientLocalMs,rtt:prevRttMs} → {type:"pong",at,serverAt}. send at start then every 2s. offset=serverAt-(at+now)/2. All outgoing capturedAt,sentAt use server-adjusted epoch ms. RTT separate from delivery latency.
TX client {type:"score",seq,left,right,confidence:0.99,capturedAt,ocrMs,captureMs} integers 0..9999999999 both scores, confidence 0..1, times ms. Immediate on change, also verified unchanged every 200ms as heartbeat. {type:"lost"} on recognition loss. Server {type:"ack",seq,ok:true,serverAt} or ok:false,reason. No green until successful ACK for current recognition. No game pixels. Officer/admin with tx enabled {type:"command",seq,action:"hold"|"fire",sentAt} → same ack format. Client {type:"render",kind:"score"|"command",id,at:serverAdjustedEpochMs,client:"web"|"android"} after first render of unique event, id from state.score.id or state.command.id.
Server broadcast {type:"state",serverAt,war:integer,guilds:["우리 길드","상대 길드"],score:null|{id:string,left,right,at:serverAcceptedMs,capturedAt,delayMs},command:null|{id:string,action:"hold"|"fire",by,at:serverAcceptedMs,sentAt},active:healthyCount,total:txCount,receivers:rxCount,primary:null|name,live:boolean,lastSeen:null|epochMs}. score.at = last score change. lastSeen = last healthy report (stale age). Clear chart on war change. Server sends state on change and periodic sync. {type:"error",reason}.
config = {left:[x,y,w,h],right:[x,y,w,h],confidence:0.80,maxJump:50000,fps:20, ...} relative floats, see server/models.py for exact defaults and bounds. Legacy markers are cleared. Only the two score regions are used.
Admin GET /api/admin returns {system:{cpu,ram,netIn,netOut,uptime},state,senders:[{name,rtt,ocrMs,captureMs,delayMs,ageMs,confidence,healthy}],users:[{id,name,role}],wars:[{war,guilds,left,right,start,end}],commands:[{by,action,at,war}],errors:[{at,message}],metrics:{key:{avg,p95,p99,n}},config,pending:null|{left,right}}. CPU/RAM percent, bytes/sec, uptime seconds. POST /api/admin/role {name,role:"member"|"officer"}, /api/admin/config full config, /api/admin/war {guilds:["name","name"]} starts new empty war, /api/admin/restart {}, use the user's opaque id in role.name. Officer creation and renewal return {ok:true,code}. Reissue and removal invalidate the previous officer sessions. Shared-code sessions never acquire command powers. Admin REST refresh manually or 5s when visible.
Web alert file /static/alert.mp3. All web files served at /static/*; / serves web/index.html and /admin serves web/admin.html.

Manual roster review is opt-in and client-local. No gesture actions, no roster names, rows or pixels on the wire.
- hello.onlineHistory = [[completedAt,online,total], ...], state.online = null or {id,war,at,online,total}, state.surveying = boolean.
- An authenticated tx admin/officer sends {type:"surveyStart",war}. Server issues {type:"survey",ok:true,phase:"started",ticket}. This reserves the current war for one connection, maximum 180 s.
- {type:"surveyCancel",ticket} → phase "cancelled". Disconnect, loss of role or tx, expiry and war change invalidate the reservation.
- {type:"surveyDone",ticket,completedAt,online,total,unique} → phase "done" only when 0 <= online <= total == unique and completion is recent. Failure {type:"survey",ok:false,reason}. Only complete aggregate results enter the chart. This constraint cannot independently prove the accuracy of an untrusted phone.

Added in relay 1.4:
- POST /api/guest {} → same shape as login, role "member". No code. Rate limited. Guests can send scores and roster counts, never commands. The shared guild code still works for older apps.
- POST /api/admin/officer {label, code?} → {ok:true,code}. The label is shown as the author of commands. Without code the server issues a random one. A chosen code is 6-64 printable ASCII characters without spaces and must not start with officer_ (422) or be in use (409). After 20 wrong codes in 10 minutes, counted for all visitors together, chosen codes get 429 until the window passes. Issued officer_ codes, the administrator code and existing sessions keep working.
- Any tx client may send {type:"roster",war,online,total,seen,completedAt} without a reservation. Accepted when online <= seen <= total and seen is at least 80% of total. Reply {type:"roster",ok,reason}. state.online gains seen. The surveyStart/surveyDone flow remains for app 0.1.3.
- Relay 1.5: command action "clear" (officer/admin) sets state.command to null on every client.
- A lone sender may settle a change above maxJump after 1.2 s of consistent reports, and a decrease after 5 s. With another healthy sender two matching reports are required.

## 재화표

모든 요청에 `Authorization: Bearer <세션>`이 필요하다. 값의 이름과 범위는 `server/resources.py`의 `Values`를 따른다.

| 요청 | 권한 | 내용 |
|---|---|---|
| `GET /api/resources` | 접속자 | 열, 닉네임별 값과 예상 점수. `registered`는 이번 주에 재화를 적었는지, `points.assumed`는 총 보너스가 없어 대신 쓴 %다. `members`는 정원, `nextReset`은 다음 초기화 시각이다. 간부에게는 삭제한 열과 닉네임도 준다 |
| `POST /api/resources` | 접속자 | `{name, key, values}`. `key`는 기기가 만든 20자 이상 값. 보내지 않은 값은 유지한다 |
| `POST /api/resources/mine` | 접속자 | `{name, key}`. 키가 맞으면 저장된 값을 준다 |
| `POST /api/resources/shift` | 접속자 | `{name, key, shift}`. `shift`는 `am`, `pm`, 취소는 `null`. 키가 닉네임의 키와 맞아야 한다. 월요일(전쟁 없는 날)은 409. `GET /api/resources`의 `shifts`가 `{day, am, pm}`으로 오늘의 일차와 지원자, 그날 점수를 준다 |
| `POST /api/resources/device` | 접속자 | 웹 전용. `{key?}`를 보내면 그 키를, 없으면 쿠키의 키나 새 키를 `{key}`로 주고 쿠키에 보관한다. Safari가 저장 공간을 비워도 닉네임이 잠기지 않게 한다 |
| `POST /api/resources/estimate` | 접속자 | `values`만 보내 `{points, days, parts}`를 받는다. `days`는 일차별 점수다. 저장하지 않는다 |
| `POST /api/resources/column` | 간부 | `{key, deleted}`. 열 삭제와 되돌리기 |
| `POST /api/resources/row` | 간부 | `{name, action}`. `delete`, `restore`, `unlock` |
| `POST /api/resources/bonus` | 간부 | `{skill, mount, petMerge, mountMerge, day1..day5}`. 클랜 기술 보너스 각 0~40%, 행동과 일차를 더한다 |
