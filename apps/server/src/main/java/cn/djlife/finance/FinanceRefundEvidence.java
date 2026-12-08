package cn.djlife.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/** Source observations only; no settlement, refund event or net-spending inference. */
final class FinanceRefundEvidence {
    private static final List<String> REFUND_COLUMNS=List.of("成功退款（元）","成功退款(元)","退款金额","退款金额（元）","退款金额(元)");
    private static final List<String> STATUS_COLUMNS=List.of("交易类型","交易分类","业务类型","类型","分类");
    private FinanceRefundEvidence(){}

    static Map<String,Object> of(List<?> observations) {
        Comparator<String> amountOrder=Comparator.comparing((String value)->new BigDecimal(value)).thenComparing(Comparator.naturalOrder());
        SortedSet<String> refunds=new TreeSet<>(amountOrder),payments=new TreeSet<>(amountOrder),statuses=new TreeSet<>(),invalidRefunds=new TreeSet<>();
        boolean invalidPayment=false;
        for(Object value:observations) {
            if(!(value instanceof Map<?,?> source))continue;
            Map<?,?> normalized=source.get("normalized") instanceof Map<?,?> map?map:Map.of();
            Map<?,?> raw=source.get("raw") instanceof Map<?,?> map?map:Map.of();
            String amount=text(normalized.get("amount")).strip();
            if(!amount.isBlank()) {
                String parsed=money(amount);
                if(parsed==null)invalidPayment=true;
                else payments.add(parsed);
            }
            String status=text(normalized.get("status"));
            if(refundWord(status))statuses.add(status);
            for(String field:STATUS_COLUMNS) {
                String candidate=text(raw.get(field));
                if(refundWord(candidate))statuses.add(candidate);
            }
            for(String field:REFUND_COLUMNS) {
                String sourceValue=text(raw.get(field)).strip();
                if(sourceValue.isBlank()||Set.of("—","-","/","--").contains(sourceValue))continue;
                String parsed=money(sourceValue);
                if(parsed==null)invalidRefunds.add(field+"："+sourceValue);
                else if(new BigDecimal(parsed).signum()>0)refunds.add(parsed);
            }
        }
        String relation="none";
        if(!refunds.isEmpty()||!invalidRefunds.isEmpty()) {
            if(refunds.size()!=1||payments.size()!=1||!invalidRefunds.isEmpty()||invalidPayment||new BigDecimal(payments.first()).signum()<=0)relation="ambiguous";
            else {
                int comparison=new BigDecimal(refunds.first()).compareTo(new BigDecimal(payments.first()));
                relation=comparison==0?"equal":comparison<0?"partial":"exceeds";
            }
        }
        var result=new LinkedHashMap<String,Object>();
        result.put("mode","source_hint_only");result.put("has_hint",!refunds.isEmpty()||!statuses.isEmpty()||!invalidRefunds.isEmpty());
        result.put("refund_amounts",List.copyOf(refunds));result.put("payment_amounts",List.copyOf(payments));
        result.put("status_values",List.copyOf(statuses));result.put("amount_relation",relation);
        result.put("unparseable_refund_values",List.copyOf(invalidRefunds));
        return result;
    }
    private static boolean refundWord(String value) {
        String lowered=value.toLowerCase(Locale.ROOT);
        for(String word:List.of("退款","退货","退回","退费","退还","refund"))if(lowered.contains(word))return true;
        return false;
    }
    private static String money(String source) {
        try {
            String cleaned=source.strip().replace(",","").replace("￥","").replace("¥","").replace("元","").strip();
            BigDecimal value=new BigDecimal(cleaned);
            if(value.signum()<0)return null;
            return value.setScale(2,RoundingMode.UNNECESSARY).toPlainString();
        } catch(NumberFormatException|ArithmeticException e){return null;}
    }
    private static String text(Object value){return value==null?"":value.toString();}
}
