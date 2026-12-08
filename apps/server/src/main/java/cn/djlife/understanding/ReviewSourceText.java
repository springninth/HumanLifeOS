package cn.djlife.understanding;

import cn.djlife.knowledge.HumanRecordText;
import com.fasterxml.jackson.databind.JsonNode;

/** Review display only: strip explicit provenance lines, never rewrite natural prose or a real title. */
public final class ReviewSourceText {
    private ReviewSourceText() {}
    public static boolean technical(String text){String value=text.stripLeading();return value.startsWith("日期取自")||value.startsWith("来源汇总")||value.matches("(?is)^SHA[- ]?256\\s*[:：].*")||value.matches("[a-fA-F0-9]{64}");}
    public static HumanRecordText.Display display(String raw,JsonNode doc){
        var original=HumanRecordText.display(raw,doc,"");
        if(!technical(original.title())&&!technical(original.body()))return original;
        StringBuilder visible=new StringBuilder();for(String line:raw.split("\\R")){
            String label=line.stripLeading().replaceFirst("^[#>]+\\s*","");
            if(technical(label))continue;
            visible.append(line).append('\n');
        }
        var cleaned=HumanRecordText.display(visible.toString(),technical(original.title())?null:doc,"");
        return new HumanRecordText.Display(technical(original.title())?cleaned.title():original.title(),cleaned.body());
    }
}
