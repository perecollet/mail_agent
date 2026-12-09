package dev.perecollet.mailagent.architecture.fixtures.sync.application;

import dev.perecollet.mailagent.architecture.fixtures.sync.adapter.PlainAdapter;

/** Violates: application depends on an adapter. */
public class ApplicationUsingAdapter {
    private final PlainAdapter adapter = new PlainAdapter();

    PlainAdapter adapter() {
        return adapter;
    }
}
