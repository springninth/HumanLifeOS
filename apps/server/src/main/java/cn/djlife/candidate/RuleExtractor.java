package cn.djlife.candidate;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Small, explicit local rules. These suggestions are never canonical facts. */
public final class RuleExtractor {
    public static final String VERSION="purchase-keywords-v1";
    public record Suggestion(int start,int end,String quote,String classification,String title,BigDecimal amount,boolean relativeDate) {}
    private static final Pattern SENTENCE=Pattern.compile("[^。！？!?；;\\r\\n]+[。！？!?；;]?");
    private static final Pattern RELEVANT=Pattern.compile("买|购入|购买|退款|退货");
    private static final Pattern PLAN=Pattern.compile("想买|想.*购买|打算|计划|准备|希望|如果|假如|要是|考虑|想要|想购入");
    private static final Pattern NEGATIVE=Pattern.compile("没买|没有买|未买|不买|没购买|没有购买|并未|尚未|没能|取消|买不起|买不到");
    private static final Pattern REFUND=Pattern.compile("退款|退货|退了|退回");
    private static final Pattern PURCHASE=Pattern.compile("买了|买到|买下|购入|购买了|已购买");
    private static final Pattern AMOUNT=Pattern.compile("(?<![\\d.,，负-])(?:花了?|花费|支付|实付|共计|价格为)?\\s*([0-9]{1,12}(?:\\.[0-9]{1,2})?)\\s*(?:元|块)(?![\\d.])");
    public static List<Suggestion> extract(String text){
        var out=new ArrayList<Suggestion>();var matcher=SENTENCE.matcher(text);
        while(matcher.find()){
            String raw=matcher.group(),quote=raw.strip();if(quote.isEmpty()||!RELEVANT.matcher(quote).find())continue;
            int start=matcher.start()+raw.indexOf(quote);
            boolean plan=PLAN.matcher(quote).find(),neg=NEGATIVE.matcher(quote).find(),refund=REFUND.matcher(quote).find(),purchase=PURCHASE.matcher(quote).find();
            String classification=refund?"refund":neg?"negated":plan?"plan":purchase?"purchase":"uncertain";
            if(purchase&&(plan||neg||refund))classification="uncertain";
            String title=quote.replaceAll("[。！？!?；;]$","");
            var item=Pattern.compile("(?:购买了|已购买|买了|买到|买下|购入)(.+?)(?=，|,|花|支付|实付|[0-9]|[。！？!?；;]|$)").matcher(quote);
            if(item.find()&&!item.group(1).isBlank())title=item.group(1).strip();
            if(title.length()>200)title=title.substring(0,200);
            var amounts=new ArrayList<BigDecimal>();var money=AMOUNT.matcher(quote);while(money.find())amounts.add(new BigDecimal(money.group(1)));
            boolean ambiguousMoney=Pattern.compile("美元|港币|港元|日元|欧元|英镑|澳元|加元|台币|台幣|韩元|[$€£]|\\d[,，]\\d|\\d+元\\d|\\d+块\\d|负\\d|-\\d|[约左右]|预算").matcher(quote).find();
            BigDecimal amount=classification.equals("purchase")&&amounts.size()==1&&!ambiguousMoney?amounts.get(0):null;
            boolean relative=Pattern.compile("昨天|前天|明天|去年|上周|上个月|\\d{4}[-年./]|\\d+月\\d+日").matcher(quote).find();
            out.add(new Suggestion(start,start+quote.length(),quote,classification,title,amount,relative));
            if(out.size()>=200)break;
        }return out;
    }
}
