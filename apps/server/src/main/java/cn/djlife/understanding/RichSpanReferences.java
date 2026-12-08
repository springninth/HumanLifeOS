package cn.djlife.understanding;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.regex.Pattern;

/** Align the whole rich document in order, rather than binding every repeated sentence by text. */
final class RichSpanReferences {
    record Result(List<JsonNode> targets,boolean ambiguous) {}
    private record Mapped(String value,List<Integer> offsets) {}
    private RichSpanReferences() {}
    static Result resolve(String original,JsonNode document,int quoteStart,int quoteEnd,String quote) {
        if(document==null||document.isNull())return new Result(List.of(),false);
        Mapped raw=normalize(original);List<JsonNode> targets=new ArrayList<>();boolean[] ambiguous={false};int[] cursor={0};
        visit(document,raw,cursor,quoteStart,quoteEnd,normalize(quote).value,targets,ambiguous);
        return new Result(targets,ambiguous[0]);
    }
    private static void visit(JsonNode node,Mapped raw,int[] cursor,int quoteStart,int quoteEnd,String quote,List<JsonNode> targets,boolean[] ambiguous) {
        if(Set.of("paragraph","heading").contains(node.path("type").asText())) {
            StringBuilder plain=new StringBuilder();List<Map.Entry<Integer,JsonNode>> references=new ArrayList<>();flatten(node,plain,references);Mapped projected=normalize(plain.toString());int at=projected.value.isEmpty()?-1:raw.value.indexOf(projected.value,cursor[0]);
            if(at<0){if(!references.isEmpty()&&!quote.isEmpty()&&projected.value.contains(quote))ambiguous[0]=true;return;}
            cursor[0]=at+projected.value.length();var sentences=Pattern.compile("[^。！？!?；;\\r\\n]+[。！？!?；;]?").matcher(plain);List<int[]> ranges=new ArrayList<>();while(sentences.find())ranges.add(new int[]{sentences.start(),sentences.end()});
            for(var reference:references) {int[] chosen=null;for(var range:ranges)if(reference.getKey()>=range[0]&&reference.getKey()<=range[1]){chosen=range;break;}if(chosen==null)continue;int first=-1,last=-1;for(int n=0;n<projected.offsets.size();n++)if(projected.offsets.get(n)>=chosen[0]&&projected.offsets.get(n)<chosen[1]){if(first<0)first=n;last=n;}
                if(first<0)continue;int start=raw.offsets.get(at+first),end=raw.offsets.get(at+last)+1;
                if(quoteStart<end&&start<quoteEnd)for(JsonNode target:reference.getValue())targets.add(target);
            }
        } else if(node.path("content").isArray())for(JsonNode child:node.get("content"))visit(child,raw,cursor,quoteStart,quoteEnd,quote,targets,ambiguous);
    }
    private static void flatten(JsonNode node,StringBuilder text,List<Map.Entry<Integer,JsonNode>> references) {
        String type=node.path("type").asText();if(type.equals("lifeReference"))references.add(Map.entry(text.length(),node.path("attrs").path("targets")));else if(type.equals("text"))text.append(node.path("text").asText());else if(type.equals("hardBreak"))text.append('\n');else if(node.path("content").isArray())for(JsonNode child:node.get("content"))flatten(child,text,references);
    }
    private static Mapped normalize(String text) {
        var value=new StringBuilder();var offsets=new ArrayList<Integer>();for(int i=0;i<text.length();i++) {
            char c=text.charAt(i);if(c=='〔'){int end=text.indexOf('〕',i+1);if(end>=0&&end-i<=161){i=end;continue;}}
            if(c=='\\'&&i+1<text.length()&&isPunctuation(text.charAt(i+1))){i++;c=text.charAt(i);}
            if(Character.isWhitespace(c)||"*_~`".indexOf(c)>=0)continue;value.append(c);offsets.add(i);
        }return new Mapped(value.toString(),offsets);
    }
    private static boolean isPunctuation(char c){return c>=33&&c<=47||c>=58&&c<=64||c>=91&&c<=96||c>=123&&c<=126;}
}
