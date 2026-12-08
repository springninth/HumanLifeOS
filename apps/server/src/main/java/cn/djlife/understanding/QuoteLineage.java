package cn.djlife.understanding;

import java.util.Objects;

/** Exact cross-revision evidence reuse, never a title or semantic similarity decision. */
final class QuoteLineage {
    private QuoteLineage() {}
    static boolean sameUniqueQuote(String current,String previous,String quote,Object currentDate,Object previousDate){
        return !quote.isBlank()&&current.indexOf(quote)>=0&&current.indexOf(quote)==current.lastIndexOf(quote)
            &&previous.indexOf(quote)>=0&&previous.indexOf(quote)==previous.lastIndexOf(quote)
            &&Objects.toString(currentDate,"").equals(Objects.toString(previousDate,""));
    }
}
