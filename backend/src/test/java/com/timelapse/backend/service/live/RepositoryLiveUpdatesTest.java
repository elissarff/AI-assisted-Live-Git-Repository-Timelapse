package com.timelapse.backend.service.live;

import java.net.InetSocketAddress;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.*;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepositoryLiveUpdatesTest {
    WebSocketSession session(String id,UUID key,String ip){
        var session=mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);when(session.getAttributes()).thenReturn(Map.of("repositoryKey",key));
        when(session.getRemoteAddress()).thenReturn(new InetSocketAddress(ip,1234));when(session.isOpen()).thenReturn(true);
        return session;
    }
    @Test void emitsOnlyTheAffectedRepositoryAndCoalescesUpdates() throws Exception {
        var updates=new RepositoryLiveUpdates(new ObjectMapper(), new org.springframework.core.task.SyncTaskExecutor());
        try{
            UUID key=UUID.randomUUID(),other=UUID.randomUUID();
            var first=session("a",key,"127.0.0.1");var second=session("b",other,"127.0.0.1");
            var latch=new CountDownLatch(1);var payload=new AtomicReference<String>();
            doAnswer(inv->{payload.set(((TextMessage)inv.getArgument(0)).getPayload());latch.countDown();return null;}).when(first).sendMessage(any());
            updates.afterConnectionEstablished(first);updates.afterConnectionEstablished(second);
            updates.changed(key);updates.changed(key);updates.flush();
            assertTrue(latch.await(5,TimeUnit.SECONDS));
            assertTrue(payload.get().contains(key.toString()));assertTrue(payload.get().contains("repository.updated"));
            assertFalse(payload.get().contains("commit"));verify(second,never()).sendMessage(any());
        }finally{updates.shutdown();}
    }
    @Test void connectionAdmissionIsBoundedPerIpAndCloseReleasesCapacity() throws Exception {
        var updates=new RepositoryLiveUpdates(new ObjectMapper(), new org.springframework.core.task.SyncTaskExecutor());
        try{
            UUID key=UUID.randomUUID();var first=session("0",key,"127.0.0.1");updates.afterConnectionEstablished(first);
            for(int i=1;i<4;i++)updates.afterConnectionEstablished(session(""+i,key,"127.0.0.1"));
            var excess=session("excess",key,"127.0.0.1");updates.afterConnectionEstablished(excess);
            verify(excess).close(CloseStatus.SERVICE_OVERLOAD);
            updates.afterConnectionClosed(first,CloseStatus.NORMAL);
            var replacement=session("replacement",key,"127.0.0.1");updates.afterConnectionEstablished(replacement);
            verify(replacement,never()).close(any());
        }finally{updates.shutdown();}
    }
}
