package io.paymesh.simulator;

import java.util.Map;
import java.util.Random;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class SimulatorApplication {

    public static void main(String[] args) {
        SpringApplication.run(SimulatorApplication.class, args);
    }

    @Bean
    Banks banks() {
        Random random = new Random();
        return new Banks(Map.of(
                "ALPHA", new Bank(new Bank.Behaviour(0.97, 120, 0.02, 0.02, true, 100, 10_000_000, 5_000), random),
                "BETA", new Bank(new Bank.Behaviour(0.95, 250, 0.01, 0.01, true, 100, 20_000_000, 5_000), random),
                "GAMMA", new Bank(new Bank.Behaviour(0.90, 80, 0.03, 0.03, true, 100, 5_000_000, 5_000), random)));
    }
}
