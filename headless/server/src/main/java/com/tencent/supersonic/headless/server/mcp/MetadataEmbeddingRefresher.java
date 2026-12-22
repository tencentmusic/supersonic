package com.tencent.supersonic.headless.server.mcp;

import com.tencent.supersonic.headless.server.task.MetaEmbeddingTask;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 元数据变更后的语义检索索引自动刷新调度器（issue #32 子项③）。
 *
 * <p>MCP 元数据写工具（create/update/delete 模型、维度、指标、关系）成功后经由
 * DatasourceMetadataService#refreshMetadata 调度一次 {@link MetaEmbeddingTask#reloadMetaEmbedding()}，
 * 与隐藏端点 GET /api/semantic/knowledge/embedding/reload 完全同源，保证：
 *
 * <ul>
 *   <li>异步执行，不阻塞工具返回；</li>
 *   <li>抖动合并：刷新排队/进行期间的新变更只置 dirty 标记，不重复排队；</li>
 *   <li>最终一致：刷新收尾后又出现的新变更会触发下一轮刷新。</li>
 * </ul>
 */
@Component
@Slf4j
public class MetadataEmbeddingRefresher {

    private final Executor executor;
    private final MetaEmbeddingTask metaEmbeddingTask;

    private final AtomicBoolean draining = new AtomicBoolean(false);
    private final AtomicBoolean dirty = new AtomicBoolean(false);

    /** 已完成的刷新轮数，供观测/测试等待刷新收尾。 */
    private final AtomicLong completedRounds = new AtomicLong();

    public MetadataEmbeddingRefresher(@Qualifier("eventExecutor") Executor executor,
            MetaEmbeddingTask metaEmbeddingTask) {
        this.executor = executor;
        this.metaEmbeddingTask = metaEmbeddingTask;
    }

    /** 元数据变更成功后调用：异步安排一次（或合并进进行中的）embedding 全量刷新。 */
    public void scheduleReload() {
        dirty.set(true);
        if (draining.compareAndSet(false, true)) {
            try {
                executor.execute(this::drain);
            } catch (Exception e) {
                draining.set(false);
                log.warn("Failed to schedule meta embedding reload", e);
            }
        }
    }

    private void drain() {
        try {
            while (dirty.compareAndSet(true, false)) {
                long start = System.currentTimeMillis();
                try {
                    metaEmbeddingTask.reloadMetaEmbedding();
                    completedRounds.incrementAndGet();
                } catch (Exception e) {
                    log.warn("Meta embedding reload after metadata change failed", e);
                }
                log.debug("Meta embedding reload after metadata change took {} ms",
                        System.currentTimeMillis() - start);
            }
        } finally {
            draining.set(false);
        }
        // 收尾瞬间又进入的新变更：再排一轮，保证最终一致
        if (dirty.get()) {
            scheduleReload();
        }
    }

    /** 已完成的刷新轮数（观测用）。 */
    public long completedRounds() {
        return completedRounds.get();
    }
}
