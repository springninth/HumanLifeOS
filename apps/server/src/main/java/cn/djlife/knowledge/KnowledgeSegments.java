package cn.djlife.knowledge;

import java.util.*;

/** Coordinates always refer to unmodified read.text; field summaries are explicitly a different scope. */
final class KnowledgeSegments {
    static final String VERSION="cp400-overlap64-prefix64-adaptive-v1";
    record Segment(String scope,Integer start,Integer end,String snippet) {}
    static String prefix(String type,String title){String text=type+" | "+title;return points(text,64)+"\n";}
    static String points(String text,int max){return text.substring(0,text.offsetByCodePoints(0,Math.min(max,text.codePointCount(0,text.length()))));}
    static List<Segment> split(String text,String scope){var result=new ArrayList<Segment>();int start=0;while(start<text.length()){int count=text.codePointCount(start,text.length()),end=text.offsetByCodePoints(start,Math.min(400,count));result.add(new Segment(scope,scope.equals("text_span")?start:null,scope.equals("text_span")?end:null,text.substring(start,end)));if(end==text.length())break;start=text.offsetByCodePoints(end,-64);}return result;}
    static List<Segment> smaller(Segment value){String text=value.snippet();int count=text.codePointCount(0,text.length());if(count<2)return List.of();int middle=count/2,overlap=count>64?8:0,left=text.offsetByCodePoints(0,middle+overlap),right=text.offsetByCodePoints(0,middle-overlap);Integer start=value.start();return List.of(new Segment(value.scope(),start,start==null?null:start+left,text.substring(0,left)),new Segment(value.scope(),start==null?null:start+right,value.end(),text.substring(right)));}
}
