package org.privatenav.core.testing

import mockwebserver3.MockResponse

fun res(name: String): String =
    requireNotNull(Thread.currentThread().contextClassLoader.getResource(name)) { "missing fixture $name" }.readText()

fun ok(body: String): MockResponse = MockResponse.Builder().code(200).body(body).build()
fun code(c: Int, body: String = ""): MockResponse = MockResponse.Builder().code(c).body(body).build()
