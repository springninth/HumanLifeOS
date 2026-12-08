package cn.djlife.knowledge;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class HumanRecordTextTest {
    @Test void escapedHeadingLinksAndBulletsHaveHumanProjectionOnly() {
        var result=HumanRecordText.display("# DJlife\\_OS\n[学习](https://example.invalid)\n- 中文项目",null,"");assertEquals("DJlife_OS",result.title());assertEquals("学习\n中文项目",result.body());
    }
    @Test void sourceLabelCannotReplaceBodyAndTitleIsNotDuplicated() {
        var result=HumanRecordText.display("今天学习。\n正文补充",null,"");assertEquals("今天学习",result.title());assertEquals("正文补充",result.body());
    }
}
