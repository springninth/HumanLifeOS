package cn.djlife;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class LifeOsApplication {
    public static void main(String[] args) { SpringApplication.run(LifeOsApplication.class, args); }
}
