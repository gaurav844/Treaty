package app.tether

fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
