package store;

import model.Content;

import java.util.Optional;

/** Content metadata lookup. Production: the content service. */
public interface ContentCatalog {
    Optional<Content> find(String contentId);
}
