package cn.djlife.backup;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.UUID;

/** Restores to a new database without starting web services or scheduled scanners. */
public class RestoreBackup {
    public static void main(String[] args)throws Exception{
        if(args.length!=2)throw new IllegalArgumentException("Expected project directory and backup UUID");
        String url=System.getenv().getOrDefault("LIFEOS_DB_URL","jdbc:postgresql://127.0.0.1:54339/lifeos");
        String user=System.getenv().getOrDefault("LIFEOS_DB_USER","lifeos"),password=System.getenv("LIFEOS_DB_PASSWORD");
        var source=new DriverManagerDataSource(url,user,password);
        var backups=new DatabaseBackups(source,new ObjectMapper(),url,user,password,args[0],System.getenv().getOrDefault("LIFEOS_BACKUP_ROOT","backups"));
        try{System.out.println("Verified restored database: "+backups.restoreCopy(UUID.fromString(args[1])));System.out.println("The running database was not changed.");}finally{backups.close();}
    }
}
