package dev.perecollet.mailagent.telegram.adapter.in.bot;

import dev.perecollet.mailagent.telegram.application.port.out.TelegramMetrics;
import java.util.ArrayList;
import java.util.List;

/** In-memory {@link TelegramMetrics} that records every result, for the bot tests. */
final class RecordingTelegramMetrics implements TelegramMetrics {

    final List<UpdateResult> results = new ArrayList<>();

    @Override
    public void updateProcessed(UpdateResult result) {
        results.add(result);
    }
}
