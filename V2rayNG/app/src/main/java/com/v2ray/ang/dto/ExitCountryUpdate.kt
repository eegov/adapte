package com.v2ray.ang.dto

import java.io.Serializable

data class ExitCountryUpdate(
    val guid: String,
    val countryCode: String,
) : Serializable
