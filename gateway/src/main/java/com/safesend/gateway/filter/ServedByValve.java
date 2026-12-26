package com.safesend.gateway.filter;

import jakarta.servlet.ServletException;
import java.io.IOException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.stereotype.Component;

/**
 * Names this gateway in every answer. A valve is Tomcat's own kind of filter, and runs before all others. So an address
 * that Tomcat itself refuses gets the name as well.
 */
@Component
class ServedByValve extends ValveBase implements WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory> {

    private final String instance;

    ServedByValve(@Value("${INSTANCE_NAME}") String instance) {
        super(true);
        if (instance.isBlank()) {
            throw new IllegalStateException("INSTANCE_NAME is required");
        }
        this.instance = instance;
    }

    @Override
    public void customize(ConfigurableTomcatWebServerFactory tomcat) {
        tomcat.addEngineValves(this);
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        response.setHeader("X-Served-By", instance);
        getNext().invoke(request, response);
    }
}
