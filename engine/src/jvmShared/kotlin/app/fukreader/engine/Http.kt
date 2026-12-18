package app.fukreader.engine

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.util.concurrent.TimeUnit

/** One client for the whole app: connections to Drive are kept open and reused. */
fun driveHttp() = HttpClient(OkHttp) {
    expectSuccess = false
    engine {
        config {
            connectTimeout(10, TimeUnit.SECONDS); readTimeout(20, TimeUnit.SECONDS); writeTimeout(20, TimeUnit.SECONDS)
            retryOnConnectionFailure(true)
            // Five by default. RequestGate decides what may run; this must not hold it back.
            dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 64 })
        }
    }
}
