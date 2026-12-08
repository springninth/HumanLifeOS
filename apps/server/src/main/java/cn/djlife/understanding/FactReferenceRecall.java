package cn.djlife.understanding;

import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;

/** Local hints from registered domain facts, never raw bills or free-form historical prose. */
@Service
public class FactReferenceRecall {
    private static final Pattern FRACTIONAL_TAIL=Pattern.compile("\\s*(?:(?:元|块)(?:钱)?\\s*)?(?:[0-9零〇一二两三四五六七八九十百千万点角分毛半]|\\.[0-9])");
    private final JdbcTemplate db;
    public FactReferenceRecall(JdbcTemplate db){this.db=db;}
    public record Result(List<Map<String,Object>> items,Map<String,Object> coverage) {}
    public Result retrieve(String text,Object sourceDate){
        var amounts=new LinkedHashSet<BigDecimal>();
        var explicit=Pattern.compile("(?:人民币|RMB|CNY|[¥￥])\\s*([0-9]{1,12}(?:\\.[0-9]{1,2})?)(?![0-9.])|(?<![0-9.])([0-9]{1,12}(?:\\.[0-9]{1,2})?)\\s*(?:元|块)(?!美元|美金)|(?:花了?|支付了?|付了|消费了?)\\s*([0-9]{1,12}(?:\\.[0-9]{1,2})?)(?![0-9./年年月日号:：-])",Pattern.CASE_INSENSITIVE).matcher(text);
        int omittedAmounts=0,unsupportedFractional=0;
        while(explicit.find()){String value=explicit.group(1)!=null?explicit.group(1):explicit.group(2)!=null?explicit.group(2):explicit.group(3);if(fractionalTail(text,explicit.end())){unsupportedFractional++;continue;}String suffix=text.substring(explicit.end(),Math.min(text.length(),explicit.end()+8));if(suffix.matches("(?i)^\\s*(?:美元|美金|欧元|日元|港币|港元|英镑|分钟|小时|秒|天|年|个月|月|次|USD|EUR|JPY|HKD|GBP).*"))continue;var amount=new BigDecimal(value).stripTrailingZeros();if(amount.signum()<=0)continue;if(amounts.size()<16)amounts.add(amount);else omittedAmounts++;}
        String digits="零〇一二两三四五六七八九十百千万";
        var chinese=Pattern.compile("人民币\\s*(["+digits+"]+)(?!["+digits+"点角分亿])|(?<!["+digits+"点角分亿])(["+digits+"]+)\\s*(?:元|块)").matcher(text);
        int unsupportedChinese=0;
        while(chinese.find()){String value=chinese.group(1)!=null?chinese.group(1):chinese.group(2);if(fractionalTail(text,chinese.end())){unsupportedChinese++;unsupportedFractional++;continue;}String suffix=text.substring(chinese.end(),Math.min(text.length(),chinese.end()+8));if(suffix.matches("(?i)^\\s*(?:美元|美金|欧元|日元|港币|港元|英镑|点|角|分|USD|EUR|JPY|HKD|GBP).*")){unsupportedChinese++;continue;}Long parsed=chineseInteger(value);if(parsed==null){unsupportedChinese++;continue;}if(parsed<=0)continue;var amount=BigDecimal.valueOf(parsed).stripTrailingZeros();if(amounts.size()<16)amounts.add(amount);else omittedAmounts++;}
        var finance=new ArrayList<Map<String,Object>>();String reason=sourceDate==null?"unknown_source_date":amounts.isEmpty()?"no_explicit_rmb_amount":null;
        if(reason==null){LocalDate day=LocalDate.parse(sourceDate.toString());String placeholders=String.join(",",Collections.nCopies(amounts.size(),"?"));var args=new ArrayList<Object>();args.add(day.minusDays(3));args.add(day.plusDays(3));args.addAll(amounts);args.add(day);
            String sql="SELECT * FROM (SELECT 'finance_manual_record' AS type,id,title,event_date AS date,kind,amount,category,revision FROM finance_manual_records WHERE deleted_at IS NULL UNION ALL SELECT 'finance_ledger_event',id,title,event_date,kind,amount,category,revision FROM finance_ledger_events WHERE active AND kind<>'duplicate') f WHERE date BETWEEN ? AND ? AND amount IN ("+placeholders+") ORDER BY abs(date-?::date),date,id LIMIT 17";
            finance.addAll(db.queryForList(sql,args.toArray()).stream().map(CommandBus::normalize).toList());}
        String score="(SELECT count(*) FROM generate_series(1,greatest(length(title)-1,0)) n WHERE substr(title,n,2) ~ '[^[:space:][:punct:]]{2}' AND position(lower(substr(title,n,2)) in lower(?))>0)";
        var collections=db.queryForList("SELECT * FROM (SELECT 'collection' AS type,id,title,occurred_on AS date,kind,revision,"+score+" AS score FROM collections WHERE deleted_at IS NULL) c WHERE score>0 ORDER BY score DESC,id LIMIT 17",text).stream().map(CommandBus::normalize).toList();
        var items=new ArrayList<Map<String,Object>>();int n=Math.max(finance.size(),collections.size());for(int i=0;i<n;i++){if(i<finance.size())items.add(summary(finance.get(i)));if(i<collections.size())items.add(summary(collections.get(i)));}
        var coverage=new LinkedHashMap<String,Object>();coverage.put("supported",true);coverage.put("partial",true);coverage.put("returned",0);coverage.put("omitted_at_least",0);coverage.put("omitted_amount_hints",omittedAmounts);coverage.put("unsupported_chinese_amount_hints",unsupportedChinese);coverage.put("unsupported_fractional_amount_hints",unsupportedFractional);coverage.put("amount_scope","explicit_rmb_arabic_or_chinese_integer_no_jiao_fen");coverage.put("limit",8);coverage.put("budget_chars",2400);coverage.put("finance_reason",reason);coverage.put("finance_candidates",finance.size());coverage.put("collection_candidates",collections.size());coverage.put("coverage","bounded_date_amount_and_name");return new Result(items,coverage);
    }
    /** Do not turn a residual fraction (20元5角 / 二十块五) into a whole-yuan hint. */
    private static boolean fractionalTail(String text,int end){return FRACTIONAL_TAIL.matcher(text).region(end,text.length()).lookingAt();}
    /** Reject abbreviated/ambiguous forms such as 一百二 rather than guessing their value. */
    private static Long chineseInteger(String text){
        if(text.isEmpty()||text.length()>24)return null;long total=0,section=0;int pending=-1,lastUnit=10000;boolean zero=false,wan=false;
        for(int i=0;i<text.length();i++){char c=text.charAt(i);int digit="零一二三四五六七八九".indexOf(c);if(c=='〇')digit=0;if(c=='两')digit=2;
            if(digit>=0){if(digit==0){if(pending>=0||zero||i==0||i==text.length()-1)return text.length()==1?0L:null;zero=true;continue;}if(pending>=0)return null;pending=digit;continue;}
            int unit=switch(c){case '十'->10;case '百'->100;case '千'->1000;case '万'->10000;default->0;};if(unit==0)return null;
            if(unit==10000){if(wan||section==0&&pending<0)return null;section+=Math.max(0,pending);total=section*10000;section=0;pending=-1;lastUnit=10000;wan=true;zero=false;continue;}
            if(unit>=lastUnit||zero)return null;if(pending<0){if(unit!=10||i!=0)return null;pending=1;}section+=(long)pending*unit;pending=-1;lastUnit=unit;zero=false;
        }
        if(pending>=0){if((lastUnit>10&&(section>0||wan))&&!zero)return null;section+=pending;}
        return total+section;
    }
    private static Map<String,Object> summary(Map<String,Object> row){var item=new LinkedHashMap<String,Object>();for(String key:List.of("type","id","title","date","kind","amount","category"))if(row.containsKey(key))item.put(key,row.get(key));item.put("version",row.get("revision").toString());item.put("fact_slot",AssociationUnderstanding.factSlot(row.get("type").toString()));return item;}
}
