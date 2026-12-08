package cn.djlife.knowledge;

import java.util.*;
import java.util.regex.*;

/** A bounded explicit-link parser, not a directory search or a general Markdown renderer. */
final class VaultLinkParser {
    record Link(int start,int end,int destinationStart,int destinationEnd,String syntax,String target,String alias,boolean image,String problem) {}
    private record Destination(int start,int end,int after,String value) {}
    private record Definition(Destination destination) {}
    private VaultLinkParser() {}
    private static boolean escaped(String text,int at){int n=0;while(at>0&&text.charAt(--at)=='\\')n++;return n%2==1;}
    private static String key(String label){return label.strip().replaceAll("\\s+"," ").toLowerCase(Locale.ROOT);}
    private static int closing(String text,int start,char value){for(int n=start;n<text.length();n++)if(text.charAt(n)==value&&!escaped(text,n))return n;return -1;}
    private static Destination destination(String text,int from,int end){
        int at=from;while(at<end&&Character.isWhitespace(text.charAt(at)))at++;if(at>=end)return null;
        if(text.charAt(at)=='<'){int close=closing(text,at+1,'>');if(close<0||close>=end)return null;return new Destination(at+1,close,close+1,text.substring(at+1,close));}
        int start=at,depth=0;for(;at<end;at++){char c=text.charAt(at);if(escaped(text,at))continue;if(c=='(')depth++;else if(c==')'){if(depth==0)break;depth--;}else if(Character.isWhitespace(c)&&depth==0)break;}
        return at>start&&depth==0?new Destination(start,at,at,text.substring(start,at)):null;
    }
    static List<Link> parse(String text){
        boolean[] mask=new boolean[text.length()];char fence=0;int fenceSize=0;
        for(int start=0;start<text.length();){int end=text.indexOf('\n',start);if(end<0)end=text.length();String line=text.substring(start,end);var marker=Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$").matcher(line);boolean fenced=fence!=0;if(marker.matches()){char c=marker.group(1).charAt(0);int size=marker.group(1).length();if(fence==0){fence=c;fenceSize=size;fenced=true;}else if(c==fence&&size>=fenceSize&&marker.group(2).isBlank()){fence=0;fenced=true;}}if(fenced)Arrays.fill(mask,start,end,true);start=end+1;}
        var comments=Pattern.compile("(?s)<!--.*?-->").matcher(text);while(comments.find())Arrays.fill(mask,comments.start(),comments.end(),true);
        for(int at=0;at<text.length();at++)if(!mask[at]&&text.charAt(at)=='`'&&!escaped(text,at)){int size=1;while(at+size<text.length()&&text.charAt(at+size)=='`')size++;String delimiter="`".repeat(size);int end=text.indexOf(delimiter,at+size);if(end>=0){Arrays.fill(mask,at,end+size,true);at=end+size-1;}else at+=size-1;}
        var htmlLinks=new ArrayList<Link>();
        var html=Pattern.compile("(?is)<(?:img|a|audio|video|source|embed)\\b[^>]*?(?:src|href)\\s*=\\s*['\"]([^'\"]+)['\"][^>]*>").matcher(text);while(html.find())if(!mask[html.start()]){htmlLinks.add(new Link(html.start(),html.end(),html.start(1),html.end(1),"markdown",html.group(1),null,false,"unsupported"));Arrays.fill(mask,html.start(),html.end(),true);}
        var definitions=new LinkedHashMap<String,List<Definition>>();boolean[] definitionLine=new boolean[text.length()];
        var matcher=Pattern.compile("(?m)^ {0,3}\\[([^\\]\\r\\n]+)\\]:[ \\t]*(.*)$").matcher(text);while(matcher.find()){if(mask[matcher.start()])continue;var dest=destination(text,matcher.start(2),matcher.end(2));if(dest!=null){definitions.computeIfAbsent(key(matcher.group(1)),ignored->new ArrayList<>()).add(new Definition(dest));Arrays.fill(definitionLine,matcher.start(),matcher.end(),true);}}
        var result=new ArrayList<Link>(htmlLinks);for(int at=0;at<text.length();at++){
            if(mask[at]||definitionLine[at]||escaped(text,at))continue;int start=at;boolean image=text.charAt(at)=='!'&&at+1<text.length()&&text.charAt(at+1)=='[';int bracket=image?at+1:at;if(text.charAt(bracket)!='[')continue;
            if(bracket+1<text.length()&&text.charAt(bracket+1)=='['){int end=text.indexOf("]]",bracket+2);if(end<0){int line=text.indexOf('\n',at);if(line<0)line=text.length();result.add(new Link(start,line,start,line,"wiki",text.substring(bracket+2,line),null,image,"unsupported"));at=line-1;continue;}String inside=text.substring(bracket+2,end);int pipe=inside.indexOf('|');String target=pipe<0?inside:inside.substring(0,pipe),alias=pipe<0?null:inside.substring(pipe+1);result.add(new Link(start,end+2,start,end+2,"wiki",target,alias,image,inside.contains("\n")?"unsupported":null));at=end+1;continue;}
            int close=closing(text,bracket+1,']');if(close<0||text.substring(bracket+1,close).contains("\n"))continue;String label=text.substring(bracket+1,close);int next=close+1;
            if(next<text.length()&&text.charAt(next)=='('){var dest=destination(text,next+1,text.length());int end=-1;if(dest!=null){int tail=dest.after();while(tail<text.length()&&Character.isWhitespace(text.charAt(tail)))tail++;if(tail<text.length()&&(text.charAt(tail)=='\"'||text.charAt(tail)=='\'')){int quoted=closing(text,tail+1,text.charAt(tail));tail=quoted<0?text.length():quoted+1;while(tail<text.length()&&Character.isWhitespace(text.charAt(tail)))tail++;}if(tail<text.length()&&text.charAt(tail)==')')end=tail;}if(end<0||text.substring(close,end).contains("\n\n")){int line=text.indexOf('\n',at);if(line<0)line=text.length();result.add(new Link(start,line,start,line,"markdown",dest==null?text.substring(next+1,line):dest.value(),label,image,"unsupported"));at=line-1;continue;}result.add(new Link(start,end+1,dest.start(),dest.end(),"markdown",dest.value(),label,image,label.contains("[")?"unsupported":null));at=end;continue;}
            String reference=label;int end=close+1;if(next<text.length()&&text.charAt(next)=='['){int tail=closing(text,next+1,']');if(tail<0)continue;reference=text.substring(next+1,tail);if(reference.isEmpty())reference=label;end=tail+1;}else if(!definitions.containsKey(key(label)))continue;
            var found=definitions.getOrDefault(key(reference),List.of());if(found.size()!=1){result.add(new Link(start,end,start,end,"reference",reference,label,image,found.isEmpty()?"unsupported":"ambiguous"));}else{var dest=found.get(0).destination();result.add(new Link(start,end,dest.start(),dest.end(),"reference",dest.value(),label,image,null));}at=end-1;
        }
        result.sort(Comparator.comparingInt(Link::start));return result;
    }
}
