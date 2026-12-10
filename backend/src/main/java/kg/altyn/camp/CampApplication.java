package kg.altyn.camp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@SpringBootApplication
@org.springframework.scheduling.annotation.EnableScheduling
@EnableJpaRepositories(considerNestedRepositories = true)
public class CampApplication {
    public static void main(String[] args) {
        SpringApplication.run(CampApplication.class, args);
    }
}
