package org.redisus.heal.fhir;

final class IntakeRejection extends RuntimeException {
    private final int status;

    IntakeRejection(int status, String message) {
        super(message);
        this.status = status;
    }

    int status() {
        return status;
    }

    static void require(boolean valid, String message) {
        if (!valid) {
            throw new IntakeRejection(422, message);
        }
    }
}
