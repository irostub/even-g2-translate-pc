package me.nirobase.g2translate;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class G2TranslateApplication {
    public static void main(String[] args) {
        SpringApplication.run(G2TranslateApplication.class, args);
    }
}
