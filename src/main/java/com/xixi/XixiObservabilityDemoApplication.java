package com.xixi;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * java
 * -javaagent:/Users/xixi/Desktop/个人项目/xixi-observability-demo/deploy/sk-agent/skywalking-agent.jar
 * -Dskywalking.agent.service_name=xixi::xixi-observability-demo
 * -Dskywalking.collector.backend_service=127.0.0.1:11800
 * -jar xxx.jar
 */
@SpringBootApplication
public class XixiObservabilityDemoApplication {

	public static void main(String[] args) {
		SpringApplication.run(XixiObservabilityDemoApplication.class, args);
	}

}
