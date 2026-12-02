package com.omdhote.matching;

import java.util.List;

/**
 * Outcome of submitting an order.
 *
 * @param orderId         id given to the order (0 when rejected)
 * @param status          status right after matching
 * @param filledQuantity  quantity traded immediately while the order was being matched
 * @param restingQuantity quantity now waiting on the book (0 if the order is done)
 * @param rejectReason    why the order was rejected, otherwise null
 * @param trades          trades produced by this order, in execution order
 */
public record SubmitResult(long orderId, OrderStatus status, long filledQuantity, long restingQuantity,
                           String rejectReason, List<Trade> trades) {

    static SubmitResult rejected(String reason) {
        return new SubmitResult(0, OrderStatus.REJECTED, 0, 0, reason, List.of());
    }

    public boolean isRejected() {
        return status == OrderStatus.REJECTED;
    }
}
