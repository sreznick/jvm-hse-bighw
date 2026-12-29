package ru.hse.logs.source

import java.io.ByteArrayOutputStream
import java.net.http.HttpResponse.BodySubscriber
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Flow

/** Накапливает тело ответа, но прерывает загрузку, как только оно превысит [limit]. Результат тогда — null. */
internal class LimitedBody(private val limit: Int) : BodySubscriber<ByteArray?> {
    private val result = CompletableFuture<ByteArray?>()
    private val body = ByteArrayOutputStream()
    private lateinit var subscription: Flow.Subscription

    override fun getBody(): CompletionStage<ByteArray?> = result

    override fun onSubscribe(subscription: Flow.Subscription) {
        this.subscription = subscription
        subscription.request(1)
    }

    override fun onNext(buffers: List<ByteBuffer>) {
        if (result.isDone) return
        for (buffer in buffers) {
            if (buffer.remaining() > limit - body.size()) {
                subscription.cancel()
                result.complete(null)
                return
            }
            val chunk = ByteArray(buffer.remaining())
            buffer.get(chunk)
            body.write(chunk, 0, chunk.size)
        }
        subscription.request(1)
    }

    override fun onError(error: Throwable) {
        result.completeExceptionally(error)
    }

    override fun onComplete() {
        result.complete(body.toByteArray())
    }
}
