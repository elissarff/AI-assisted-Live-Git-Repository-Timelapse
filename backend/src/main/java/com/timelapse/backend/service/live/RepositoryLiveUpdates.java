package com.timelapse.backend.service.live;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import jakarta.annotation.PreDestroy;
import tools.jackson.databind.ObjectMapper;

/** Small invalidation messages only; Git/REST remain authoritative. */
@Component
public class RepositoryLiveUpdates extends TextWebSocketHandler {
    private final ObjectMapper mapper;
    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final java.util.concurrent.Executor sends;

    private static final class Client {
        final UUID repository;
        final String ip;
        final WebSocketSession socket;
        final AtomicBoolean sending = new AtomicBoolean();
        final AtomicBoolean dirty = new AtomicBoolean();
        volatile long lastSent = System.nanoTime();
        Client(UUID key, String ip, WebSocketSession socket) {
            this.repository=key; this.ip=ip;
            this.socket=new ConcurrentWebSocketSessionDecorator(socket, 5000, 4096);
        }
    }
    public RepositoryLiveUpdates(ObjectMapper mapper,
            @org.springframework.beans.factory.annotation.Qualifier("applicationTaskExecutor") java.util.concurrent.Executor sends) {
        this.mapper=mapper; this.sends=sends;
    }

    public void changed(UUID repository) {
        clients.values().stream().filter(c->c.repository.equals(repository)).forEach(c->c.dirty.set(true));
    }

    @Override public synchronized void afterConnectionEstablished(WebSocketSession session) throws Exception {
        UUID key=(UUID)session.getAttributes().get("repositoryKey");
        InetSocketAddress remote=session.getRemoteAddress();
        String ip=remote==null?"unknown":remote.getAddress().getHostAddress();
        if (key==null || clients.size()>=64 || clients.values().stream().filter(c->c.ip.equals(ip)).count()>=4) {
            session.close(CloseStatus.SERVICE_OVERLOAD); return;
        }
        if (session instanceof org.springframework.web.socket.adapter.standard.StandardWebSocketSession standard) {
            var nativeSession = standard.getNativeSession();
            nativeSession.getUserProperties().put("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT", 5000L);
            nativeSession.getUserProperties().put("org.apache.tomcat.websocket.SESSION_CLOSE_TIMEOUT", 5000L);
            nativeSession.setMaxIdleTimeout(90000);
        }
        session.setTextMessageSizeLimit(1024);
        session.setBinaryMessageSizeLimit(1024);
        clients.put(session.getId(),new Client(key,ip,session));
    }
    @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) { clients.remove(session.getId()); }
    @Override public void handleTransportError(WebSocketSession session, Throwable error) { close(session.getId()); }
    @Override protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        // This is a server-to-browser invalidation channel, never a command interface.
        session.close(CloseStatus.NOT_ACCEPTABLE);
    }
    private void close(String id) {
        Client client=clients.remove(id);
        if(client!=null)try{client.socket.close(CloseStatus.SERVER_ERROR);}catch(IOException ignored){}
    }
    @Scheduled(fixedDelay=1000)
    public void flush() {
        long now=System.nanoTime();
        for(var entry:clients.entrySet()) {
            Client c=entry.getValue();
            if(!c.dirty.get() && now-c.lastSent<TimeUnit.SECONDS.toNanos(25))continue;
            if(!c.sending.compareAndSet(false,true))continue;
            try { sends.execute(()->{
                try {
                    if(!c.socket.isOpen()){close(entry.getKey());return;}
                    if(c.dirty.getAndSet(false)) {
                        c.socket.sendMessage(new TextMessage(mapper.writeValueAsString(Map.of(
                            "type","repository.updated","repositoryId",c.repository.toString()))));
                    } else c.socket.sendMessage(new PingMessage());
                    c.lastSent=System.nanoTime();
                }catch(Exception ex){close(entry.getKey());}finally{c.sending.set(false);}
            }); }catch(java.util.concurrent.RejectedExecutionException ex){c.sending.set(false);close(entry.getKey());}
        }
    }
    @PreDestroy public void shutdown(){for(String id:clients.keySet())close(id);}
}
