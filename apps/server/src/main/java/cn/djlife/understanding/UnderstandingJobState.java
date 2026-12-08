package cn.djlife.understanding;

import java.time.*;
import java.util.*;

/** Read-only observation of durable state. Only explicit writes/worker expiry stop a lease in storage. */
final class UnderstandingJobState {
    private UnderstandingJobState() {}
    static void observe(Map<String,Object> parent,List<Map<String,Object>> children){
        parent.putIfAbsent("stored_status",parent.get("status"));
        boolean sourceInvalid=Set.of("stale","cancelled").contains(parent.get("status"))&&"SOURCE_CHANGED".equals(parent.get("error_code"));
        Instant now=Instant.now();boolean expired=false;Object lease=parent.get("lease_until");
        for(var child:children){child.putIfAbsent("stored_status",child.get("status"));String state=lease(child,now);child.put("lease_state",state);
            if("running".equals(child.get("stored_status"))){lease=child.get("lease_until");if("expired".equals(state)&&!sourceInvalid){expired=true;stop(child,"failed","本段任务状态未按时更新，等待主动恢复；读取不会重试。");}}
        }
        String state=((Number)parent.get("schema_version")).intValue()==3?expired?"expired":children.stream().anyMatch(c->"valid".equals(c.get("lease_state")))?"valid":"none":lease(parent,now);
        parent.put("lease_state",state);parent.put("lease_until",lease);
        if(!sourceInvalid&&"running".equals(parent.get("status"))&&(expired||"expired".equals(state)))stop(parent,((Number)parent.get("schema_version")).intValue()==3?"paused":"failed","任务状态未按时更新，等待主动恢复；读取不会重试。");
        String status=parent.get("status").toString(),code=Objects.toString(parent.get("error_code"),"");
        parent.put("task_group",Set.of("queued","running").contains(status)?"active":status.equals("succeeded")?"completed":"needs_action");
        parent.put("pause_reason",code.equals("LONG_RECORD_AUTH_REQUIRED")?"authorization_required":status.equals("cancelled")?"cancelled":Set.of("failed","blocked").contains(status)||status.equals("paused")&&!code.isBlank()?"failure":status.equals("paused")?"budget_exhausted":null);
    }
    private static void stop(Map<String,Object> row,String status,String message){row.put("status",status);row.put("error_code","WORKER_LEASE_EXPIRED");row.put("message",message);}
    private static String lease(Map<String,Object> row,Instant now){if(!"running".equals(row.get("stored_status"))||row.get("lease_until")==null)return "none";Object value=row.get("lease_until");Instant until=value instanceof java.sql.Timestamp stamp?stamp.toInstant():value instanceof OffsetDateTime offset?offset.toInstant():Instant.parse(value.toString());return until.isBefore(now)?"expired":"valid";}
}
