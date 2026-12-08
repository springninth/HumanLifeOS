package cn.djlife.health;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.*;

/** Read-only daily projection of source-backed samples and workout sessions. */
final class ExtendedHealthSummary {
    private ExtendedHealthSummary(){}
    private static Map<String,Object> fields(Object... pairs){var out=new LinkedHashMap<String,Object>();for(int i=0;i<pairs.length;i+=2)out.put((String)pairs[i],pairs[i+1]);return out;}
    private static Double value(JsonNode node,String key){return node.hasNonNull(key)?node.path(key).asDouble():null;}
    private static Integer integer(JsonNode node,String key){return node.hasNonNull(key)?node.path(key).asInt():null;}
    private static Double average(double total,int count){return count==0?null:Math.round(total*10.0/count)/10.0;}
    static Map<String,Object> of(LocalDate date,List<Map<String,Object>> rows,boolean includeSamples){
        var oxygen=new ArrayList<Object>();var stressSamples=new ArrayList<Object>();var sessions=new ArrayList<Object>();
        int oxygenCount=0,stressCount=0,workoutCount=0,oxygenMin=101,oxygenMax=-1,stressMin=101,stressMax=-1,workoutMinutes=0;
        double oxygenSum=0,stressSum=0,workoutDistance=0,workoutCalories=0;boolean hasDistance=false,hasCalories=false;
        for(var row:rows){if(!date.toString().equals(row.get("observed_date")))continue;String metric=Objects.toString(row.get("metric"),"");JsonNode n=(JsonNode)row.get("normalized");Object id=row.get("id");
            if("spo2".equals(metric)){Integer score=integer(n,"spo2_pct");if(score==null||score<1||score>100)continue;oxygenCount++;oxygenSum+=score;oxygenMin=Math.min(oxygenMin,score);oxygenMax=Math.max(oxygenMax,score);if(includeSamples)oxygen.add(fields("id",id,"at",n.path("at").asText(),"spo2_pct",score));}
            else if("stress".equals(metric)){Integer score=integer(n,"score");if(score==null||score<0||score>100)continue;stressCount++;stressSum+=score;stressMin=Math.min(stressMin,score);stressMax=Math.max(stressMax,score);if(includeSamples)stressSamples.add(fields("id",id,"at",n.path("at").asText(),"score",score));}
            else if("workouts".equals(metric)){workoutCount++;int minutes=Math.max(0,n.path("duration_minutes").asInt());workoutMinutes+=minutes;Double distance=value(n,"distance_m"),calories=value(n,"calories_kcal");if(distance!=null){workoutDistance+=distance;hasDistance=true;}if(calories!=null){workoutCalories+=calories;hasCalories=true;}sessions.add(fields("id",id,"start_at",n.path("start_at").asText(),"end_at",n.path("end_at").asText(),"duration_minutes",minutes,"activity_type",n.path("activity_type").asText(),"distance_m",distance,"calories_kcal",calories,"avg_heart_rate_bpm",integer(n,"avg_heart_rate_bpm"),"max_heart_rate_bpm",integer(n,"max_heart_rate_bpm"),"total_steps",integer(n,"total_steps")));}
        }
        return fields("spo2",fields("sample_count",oxygenCount,"avg_pct",average(oxygenSum,oxygenCount),"min_pct",oxygenCount==0?null:oxygenMin,"max_pct",oxygenCount==0?null:oxygenMax,"samples",oxygen),
            "stress",fields("sample_count",stressCount,"avg_score",average(stressSum,stressCount),"min_score",stressCount==0?null:stressMin,"max_score",stressCount==0?null:stressMax,"samples",stressSamples),
            "workouts",fields("session_count",workoutCount,"total_duration_minutes",workoutCount==0?null:workoutMinutes,"distance_m",hasDistance?workoutDistance:null,"calories_kcal",hasCalories?workoutCalories:null,"sessions",sessions));
    }
}
