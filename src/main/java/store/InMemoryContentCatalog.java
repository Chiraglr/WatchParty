package store;

import model.Content;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryContentCatalog implements ContentCatalog {
    private final ConcurrentHashMap<String, Content> contents = new ConcurrentHashMap<>();

    public void add(Content content) {
        Objects.requireNonNull(content, "content");
        contents.put(content.contentId(), content);
    }

    @Override
    public Optional<Content> find(String contentId) {
        return Optional.ofNullable(contents.get(contentId));
    }
}
