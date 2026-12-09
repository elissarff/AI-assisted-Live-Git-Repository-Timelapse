package com.timelapse.backend.config;

import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.service.live.RepositoryLiveUpdates;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.server.HandshakeInterceptor;

@Configuration
@EnableWebSocket
public class RepositoryWebSocketConfig implements WebSocketConfigurer {
    private final RepositoryLiveUpdates updates;
    private final RepositoryJpaRepository repositories;
    private final String origin;
    public RepositoryWebSocketConfig(RepositoryLiveUpdates updates,RepositoryJpaRepository repositories,
            @Value("${app.frontend.origin:http://localhost:5173}") String origin) {
        this.updates=updates;this.repositories=repositories;this.origin=origin;
    }
    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(updates,"/api/repositories/*/live").setAllowedOrigins(origin).addInterceptors(new HandshakeInterceptor(){
            @Override public boolean beforeHandshake(ServerHttpRequest request,ServerHttpResponse response,WebSocketHandler handler,Map<String,Object> attributes){
                try {
                    UUID key=UUID.fromString(request.getURI().getPath().split("/")[3]);
                    if(repositories.findByRepoKey(key).isEmpty()){response.setStatusCode(HttpStatus.NOT_FOUND);return false;}
                    attributes.put("repositoryKey",key);return true;
                }catch(IllegalArgumentException|IndexOutOfBoundsException ex){response.setStatusCode(HttpStatus.BAD_REQUEST);return false;}
            }
            @Override public void afterHandshake(ServerHttpRequest request,ServerHttpResponse response,WebSocketHandler handler,Exception exception){}
        });
    }
}
