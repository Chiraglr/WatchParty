package service;

/** Input checks shared by the services. */
final class Validation {
    private Validation() {}

    static void requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
