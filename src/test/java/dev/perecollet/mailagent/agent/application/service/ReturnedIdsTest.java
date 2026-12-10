package dev.perecollet.mailagent.agent.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ReturnedIdsTest {

    @Test
    void collectsEmailIdsFromEveryResultShape() {
        ReturnedIds ids = new ReturnedIds();

        assertThat(ids.add("{\"emails\":[{\"id\":1},{\"id\":2,\"protected\":true}]}")).isEqualTo(2);
        assertThat(ids.add("{\"messages\":[{\"id\":3}],\"truncated\":false}")).isEqualTo(1);
        assertThat(ids.add("{\"date\":\"2026-10-01\",\"important\":[{\"id\":4}],\"others\":[{\"sender\":\"a\","
                + "\"count\":2}],\"protected\":[{\"id\":5}]}")).isEqualTo(2);

        assertThat(ids.mailIds()).containsExactlyInAnyOrder(1L, 2L, 3L, 4L, 5L);
        assertThat(ids.attachmentIds()).isEmpty();
    }

    @Test
    void attachmentsOfAnEmailAreAttachmentIds() {
        ReturnedIds ids = new ReturnedIds();

        assertThat(ids.add("{\"id\":10,\"subject\":\"s\",\"attachments\":[{\"id\":99,\"name\":\"a.pdf\"}]}"))
                .isEqualTo(1);

        assertThat(ids.mailIds()).containsExactly(10L);
        assertThat(ids.attachmentIds()).containsExactly(99L);
    }

    @Test
    void ignoresNonNumericIdsAndInvalidJson() {
        ReturnedIds ids = new ReturnedIds();

        assertThat(ids.add("{\"id\":\"12\"}")).isZero();
        assertThat(ids.add("not json")).isZero();

        assertThat(ids.mailIds()).isEmpty();
    }
}
