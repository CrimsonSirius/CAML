package org.chs.camlauncher.front.view.common;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PageNavigatorTest {
    @Test
    void retainPageOnlyHidesAndShows() {
        List<String> events = new ArrayList<>();
        PageNavigator<TestPage> navigator = new PageNavigator<>(page -> events.add("set:" + page.name));
        TestPage first = new TestPage("first", events);
        TestPage second = new TestPage("second", events);

        navigator.show(first, PageNavigator.Retention.RETAIN);
        navigator.show(second, PageNavigator.Retention.RETAIN);
        navigator.dispose();

        assertEquals(List.of(
                "set:first", "show:first",
                "hide:first", "set:second", "show:second",
                "hide:second"
        ), events);
    }

    @Test
    void disposePageIsDestroyedOnSwitch() {
        List<String> events = new ArrayList<>();
        PageNavigator<TestPage> navigator = new PageNavigator<>(page -> events.add("set:" + page.name));
        TestPage first = new TestPage("first", events);
        TestPage second = new TestPage("second", events);

        navigator.show(first, PageNavigator.Retention.DISPOSE);
        navigator.show(second, PageNavigator.Retention.DISPOSE);

        assertEquals(List.of(
                "set:first", "show:first",
                "hide:first", "set:second", "dispose:first", "show:second"
        ), events);
    }

    @Test
    void cachedPageSurvivesHideAndIsDisposedOnce() {
        List<String> events = new ArrayList<>();
        PageNavigator<TestPage> navigator = new PageNavigator<>(page -> events.add("set:" + page.name));
        TestPage cached = new TestPage("cached", events);
        TestPage other = new TestPage("other", events);

        navigator.show(cached, PageNavigator.Retention.CACHE);
        navigator.show(other, PageNavigator.Retention.DISPOSE);
        navigator.dispose();

        assertEquals(List.of(
                "set:cached", "show:cached",
                "hide:cached", "set:other", "show:other",
                "hide:other", "dispose:other", "dispose:cached"
        ), events);
    }

    @Test
    void repeatedShowResumesInsteadOfReset() {
        List<String> events = new ArrayList<>();
        PageNavigator<TestPage> navigator = new PageNavigator<>(page -> events.add("set:" + page.name));
        TestPage page = new TestPage("page", events);

        navigator.show(page, PageNavigator.Retention.RETAIN);
        navigator.hide();
        navigator.show(page, PageNavigator.Retention.RETAIN);

        assertEquals(List.of("set:page", "show:page", "hide:page", "show:page"), events);
    }

    @Test
    void disposeAfterCloseIsNoOp() {
        List<String> events = new ArrayList<>();
        PageNavigator<TestPage> navigator = new PageNavigator<>(page -> events.add("set:" + page.name));
        TestPage page = new TestPage("page", events);

        navigator.show(page, PageNavigator.Retention.RETAIN);
        navigator.dispose();
        navigator.show(page, PageNavigator.Retention.RETAIN);
        navigator.dispose();

        assertEquals(List.of("set:page", "show:page", "hide:page"), events);
    }

    private static final class TestPage implements PageLifecycle {
        private final String name;
        private final List<String> events;

        private TestPage(String name, List<String> events) {
            this.name = name;
            this.events = events;
        }

        @Override
        public void onShow() {
            events.add("show:" + name);
        }

        @Override
        public void onHide() {
            events.add("hide:" + name);
        }

        @Override
        public void dispose() {
            events.add("dispose:" + name);
        }
    }
}
