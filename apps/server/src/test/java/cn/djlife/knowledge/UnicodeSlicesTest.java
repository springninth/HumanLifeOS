package cn.djlife.knowledge;

import cn.djlife.platform.ApiException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UnicodeSlicesTest {
    @Test void utf16ReadRejectsMiddleOfPairAndInsufficientBudget() {
        String original="A🙂B";
        var boundary=assertThrows(ApiException.class,()->UnicodeSlices.read(original,2,2));
        assertEquals(400,boundary.status);assertEquals("KNOWLEDGE_INVALID_TEXT_BOUNDARY",boundary.code);
        var limit=assertThrows(ApiException.class,()->UnicodeSlices.read(original,1,1));
        assertEquals(400,limit.status);assertEquals("KNOWLEDGE_CHAR_LIMIT",limit.code);
    }
    @Test void adjustedContinuationMakesProgressAndReconstructsOriginal() {
        String original="A🙂B😀尾";StringBuilder joined=new StringBuilder();int start=0;
        while(start<original.length()) {String fragment=UnicodeSlices.read(original,start,2);assertFalse(fragment.isEmpty());assertValid(fragment);joined.append(fragment);start+=fragment.length();}
        assertEquals(original,joined.toString());assertEquals("",UnicodeSlices.read(original,start,1));
    }
    @Test void prefixBudgetsNeverReturnHalfCharacterEvenAtZeroOrOne() {
        assertEquals("",UnicodeSlices.prefix("🙂",0));assertEquals("",UnicodeSlices.prefix("🙂",1));assertEquals("🙂",UnicodeSlices.prefix("🙂",2));
        String original="中文🙂正文";for(int max=0;max<=original.length();max++){String prefix=UnicodeSlices.prefix(original,max);assertTrue(prefix.length()<=max);assertValid(prefix);assertTrue(original.startsWith(prefix));}
    }
    @Test void titleAndExcerptBoundariesUseCompleteCharacters() {
        var display=HumanRecordText.display("# "+"字".repeat(119)+"🙂\n正文",null,"");assertEquals(119,display.title().length());assertValid(display.title());
        String excerpt=UnicodeSlices.prefix("字".repeat(499)+"🙂更多",500);assertEquals(499,excerpt.length());assertValid(excerpt);
    }
    private static void assertValid(String value) {
        for(int i=0;i<value.length();i++) {char c=value.charAt(i);if(Character.isHighSurrogate(c)){assertTrue(i+1<value.length());assertTrue(Character.isLowSurrogate(value.charAt(++i)));}else assertFalse(Character.isLowSurrogate(c));}
    }
}
