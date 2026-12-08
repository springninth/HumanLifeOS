package cn.djlife.finance;

import java.math.BigDecimal;
import java.util.*;

/** Deterministic source checks. These do not classify or settle economic events. */
public final class FinanceReviewRules {
    private FinanceReviewRules() {}
    public static final int VERSION=1;
    public static final Map<String,String> LABELS;
    static {
        Map<String,String> labels=new LinkedHashMap<>();
        labels.put("amount","金额差异待核对");labels.put("date","跨日期待核对");
        labels.put("status","状态差异待核对");labels.put("refund","退款线索待核对");
        labels.put("transfer","资金往来或投资待核对");labels.put("unsettled","交易状态待核对");
        labels.put("fee","手续费待核对");labels.put("repeated","重复来源已归组");
        LABELS=Collections.unmodifiableMap(labels);
    }
    public static List<Map<String,Object>> assess(List<?> observations) {
        var amounts=new TreeSet<String>();var dates=new TreeSet<String>();var statuses=new TreeSet<String>();
        var reasons=new LinkedHashMap<String,Set<String>>();
        for(Object value:observations){
            var o=(Map<?,?>)value;var n=(Map<?,?>)o.get("normalized");var raw=(Map<?,?>)o.get("raw");
            amounts.add(text(n.get("amount")));String time=text(n.get("time"));if(time.length()>=10)dates.add(time.substring(0,10));
            String status=text(n.get("status"));statuses.add(status);
            var fields=new LinkedHashMap<String,String>();fields.put("状态",status);
            for(String key:List.of("交易类型","交易分类","业务类型","类型","分类"))if(raw.containsKey(key))fields.put(key,text(raw.get(key)));
            fields.forEach((field,v)->{
                if(has(v,"退款","退货","退回","退费","退还","refund"))add(reasons,"refund",field+"："+v);
                if(has(v,"转账","转入","转出","充值","提现","零钱","余额","理财","基金","投资","证券","储蓄","红包","群收款","二维码收款","信用借还","还款","transfer"))add(reasons,"transfer",field+"："+v);
                if(has(v,"失败","关闭","取消","撤销","未支付","待支付","处理中","退款中","未完成","确认中","等待","冻结","failed","closed","pending"))add(reasons,"unsettled",field+"："+v);
            });
            for(String key:List.of("成功退款（元）","成功退款(元)","退款金额","退款金额（元）","退款金额(元)"))checkMoney(reasons,raw,key,"refund");
            for(String key:List.of("服务费（元）","服务费(元)","手续费","手续费（元）","手续费(元)"))checkMoney(reasons,raw,key,"fee");
        }
        if(amounts.size()>1)add(reasons,"amount","各来源金额："+String.join(" / ",amounts));
        if(dates.size()>1)add(reasons,"date","候选日期："+String.join(" / ",dates));
        if(statuses.size()>1)add(reasons,"status","各来源状态："+String.join(" / ",statuses));
        if(observations.size()>1)add(reasons,"repeated",observations.size()+"份观察已归为同一编号方向组；不等于多次消费，也未证明跨平台去重完成。");
        var result=new ArrayList<Map<String,Object>>();
        LABELS.forEach((code,label)->{if(reasons.containsKey(code))result.add(Map.of("code",code,"label",label,"evidence",reasons.get(code)));});
        return result;
    }
    private static void checkMoney(Map<String,Set<String>> reasons,Map<?,?> raw,String field,String code){
        String value=text(raw.get(field)).strip();if(value.isEmpty()||Set.of("—","-","/","--").contains(value))return;
        try{if(new BigDecimal(value.replace(",","").replace("￥","").replace("¥","").replace("元","")).signum()!=0)add(reasons,code,field+"："+value);}
        catch(NumberFormatException e){add(reasons,code,field+"未能解析，请查看原列："+value);}
    }
    private static void add(Map<String,Set<String>> reasons,String code,String evidence){reasons.computeIfAbsent(code,k->new LinkedHashSet<>()).add(evidence);}
    private static String text(Object value){return value==null?"":value.toString();}
    private static boolean has(String value,String...words){String v=value.toLowerCase(Locale.ROOT);for(String word:words)if(v.contains(word))return true;return false;}
}
