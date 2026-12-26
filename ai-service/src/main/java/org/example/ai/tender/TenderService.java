package org.example.ai.tender;

import org.example.ai.tool.ToolExecutionContext;
import org.example.ai.gateway.GatewayUnavailableException;
import org.example.exception.AiNotFoundException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class TenderService {
    public record Card(TenderLot lot, List<TenderMatcher.Hit> hits, boolean seen, boolean saved) {}
    public record Feed(List<Card> items, boolean stale, int pending, boolean smsAvailable, boolean smsEnabled) {}

    private final TenderStore store;
    private final TenderInventory inventory;
    private final TenderSms sms;
    private final boolean enabled;

    TenderService(TenderStore store, TenderInventory inventory, TenderSms sms,
                  @Value("${ai.tenders.enabled:false}") boolean enabled) {
        this.store = store;
        this.inventory = inventory;
        this.sms = sms;
        this.enabled = enabled;
    }

    private TenderStore.Owner owner(ToolExecutionContext context) {
        if (!enabled) throw new GatewayUnavailableException("Tenders unavailable", null);
        return inventory.owner(context);
    }

    private TenderStore.Owner match(ToolExecutionContext context, boolean refresh) {
        var owner = owner(context);
        if (refresh || !store.fresh(owner)) store.sync(owner, inventory.snapshot(context, owner.company()));
        store.match(owner);
        return owner;
    }

    public Feed feed(ToolExecutionContext context) {
        return store.feed(match(context, true), sms.available());
    }

    public Feed search(ToolExecutionContext context, String q, String scope) {
        if (q.length() > 160 || q.chars().anyMatch(Character::isISOControl)
                || !List.of("matched", "all").contains(scope)) throw new IllegalArgumentException("Invalid tender search");
        // Umumiy qidiruv omborning ishlashiga bog'lanmaydi, lekin sotuvchi egaligi tekshiriladi.
        Feed result = scope.equals("all") ? store.all(owner(context), sms.available())
                : store.feed(match(context, false), sms.available());
        var terms = TenderSearch.normalize(q).split("\\s+");
        return new Feed(result.items().stream().filter(card -> TenderSearch.matches(card, terms)).toList(),
                result.stale(), result.pending(), result.smsAvailable(), result.smsEnabled());
    }

    public int unread(ToolExecutionContext context) {
        return enabled ? store.unread(match(context, false)) : 0;
    }

    public boolean view(ToolExecutionContext context, long id, Boolean saved) {
        if (id <= 0) throw new IllegalArgumentException("Invalid tender id");
        if (!store.view(owner(context), id, saved)) throw new AiNotFoundException("Tender not found or closed");
        return true;
    }

    public void consent(ToolExecutionContext context, boolean enabled) {
        sms.consent(owner(context), enabled);
    }
}
