package com.influencer.kyc.core.application.port.out;

/** Khoá chạy job định kỳ giữa nhiều pod: chỉ 1 pod chạy, pod khác bỏ qua lượt (không chờ). */
public interface JobLockPort {

    /** @return true nếu đã lấy được khoá và chạy task; false nếu pod khác đang giữ khoá. */
    boolean runExclusively(long lockKey, Runnable task);
}
