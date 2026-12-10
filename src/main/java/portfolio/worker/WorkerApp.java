package portfolio.worker;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class WorkerApp {
    public static void main(String[] args) { SpringApplication.run(WorkerApp.class, args); }
}
