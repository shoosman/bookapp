package com.shoosman.bookapp.net

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object Http {
    val client = OkHttpClient.Builder()
        .callTimeout(90, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
}
