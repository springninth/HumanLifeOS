package cn.djlife.understanding;

import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.function.Consumer;

/** Exhaust pending rows in bounded database batches; LIMIT is never an implicit coverage ceiling. */
public final class PendingSuggestions {
    public static final int BATCH_SIZE=100;
    private PendingSuggestions() {}
    public static void scan(JdbcTemplate db,String selectWhere,String alias,Consumer<java.util.Map<String,Object>> visitor){
        Object created=null,id=null;
        while(true){String tail=created==null?"":" AND ("+alias+".created_at<? OR ("+alias+".created_at=? AND "+alias+".id<?))";String sql=selectWhere+tail+" ORDER BY "+alias+".created_at DESC,"+alias+".id DESC LIMIT "+BATCH_SIZE;var rows=created==null?db.queryForList(sql):db.queryForList(sql,created,created,id);for(var row:rows)visitor.accept(CommandBus.normalize(row));if(rows.size()<BATCH_SIZE)return;var last=rows.get(rows.size()-1);created=last.get("created_at");id=last.get("id");}
    }
}
