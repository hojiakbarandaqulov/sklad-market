package org.example.ai.tender;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

public class TenderDatabaseChecks {
    public static void verify(JdbcTemplate db) throws Exception {
        var json = new ObjectMapper();
        var store = new TenderStore(json, db);
        var sms = spy(new TenderSms(db, json, "https://invalid.example", "test"));
        doThrow(new IOException()).doNothing().when(sms).send(any());
        var a = new TenderStore.Owner("a", 1);
        var b = new TenderStore.Owner("b", 1);
        var lot = TenderTest.lot(1, "paper A4", Map.of());
        var stock = List.of(new TenderMatcher.Product(1, "бумага А4", "", Map.of()),
                new TenderMatcher.Product(2, "qogoz A4", "", Map.of()));
        store.sync(a, stock);
        store.sync(b, stock);
        assertThat(store.fresh(a)).isTrue();
        sms.consent(a, true);
        assertThat(store.claim(2)).isTrue();
        assertThat(store.claim(2)).isFalse();
        store.replace(2, List.of(lot));
        assertThat(store.nextDetail()).contains(lot);
        assertThat(store.nextDetail()).isEmpty();
        assertThat(store.details(lot, lot)).isTrue();
        assertThat(store.details(lot, lot)).isFalse();
        store.publish();
        assertThat(store.waiting()).contains(a,b);
        store.match(a);
        store.match(b);
        assertThat(store.feed(a, true).items().getFirst().hits()).hasSize(2);
        assertThat(store.unread(a)).isOne();
        assertThat(store.unread(new TenderStore.Owner("a", 2))).isZero();
        assertThatThrownBy(sms::deliver).isInstanceOf(IOException.class);
        db.update("UPDATE ai_tender_match SET sms_due=now() WHERE attempts=1");
        sms.deliver();
        assertThat(store.view(a,1,true)).isTrue();
        store.replace(2,List.of(lot));
        assertThat(store.waiting()).isEmpty();
        store.match(a);
        sms.deliver();
        org.mockito.Mockito.verify(sms,times(2)).send(new TenderSms.Job("a",1,1));
        assertThat(store.feed(a, true).items().getFirst().saved()).isTrue();
        assertThat(store.unread(a)).isZero();
        assertThat(store.unread(b)).isOne();
        store.sync(b,List.of());
        store.match(b);
        assertThat(store.unread(b)).isZero();
        db.update("UPDATE ai_tender_lot SET active=false WHERE id=1");
        assertThat(store.view(a, 1, true)).isFalse();
        db.update("UPDATE ai_tender_lot SET active=true,deadline=now()-interval '1 hour' WHERE id=1");
        assertThat(store.view(a, 1, true)).isFalse();
        db.update("UPDATE ai_tender_lot SET deadline=now()-interval '8 days'");
        assertThat(store.feed(a,true).items()).isEmpty();
        store.cleanup();
        assertThat(db.queryForObject("SELECT count(*) FROM ai_tender_match", Integer.class)).isZero();
    }
}
