package me.nirobase.g2translate.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Clock;

@Configuration
public class AppConfig implements WebMvcConfigurer {
    private static final Logger log = LoggerFactory.getLogger(AppConfig.class);

    private final G2tProperties props;

    public AppConfig(G2tProperties props) {
        this.props = props;
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    ThreadPoolTaskScheduler g2tScheduler() {
        ThreadPoolTaskScheduler s = new ThreadPoolTaskScheduler();
        s.setPoolSize(2);
        s.setThreadNamePrefix("g2t-");
        return s;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOriginPatterns(props.allowedOriginList())
                .allowedMethods("GET", "POST", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type")
                .allowCredentials(false);
    }

    @Bean
    ApplicationRunner tokenConfigWarning() {
        return (ApplicationArguments args) -> {
            if (props.pcToken().isEmpty()) {
                log.warn("G2T_PC_TOKEN 설정 안 됨: POST /api/messages 는 항상 거부됩니다");
            }
            if (props.glassesToken().isEmpty()) {
                log.warn("G2T_GLASSES_TOKEN 설정 안 됨: GET /api/latest 와 /ws 는 항상 거부됩니다");
            }
        };
    }
}
