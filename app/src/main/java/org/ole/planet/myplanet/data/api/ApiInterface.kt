package org.ole.planet.myplanet.data.api

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.RequestBody
import okhttp3.ResponseBody
import org.ole.planet.myplanet.model.ChatResponse
import org.ole.planet.myplanet.model.DocumentResponse
import org.ole.planet.myplanet.model.MyPlanet
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.HeaderMap
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Streaming
import retrofit2.http.Tag
import retrofit2.http.Url

interface ApiInterface {
    @Streaming
    @GET
    suspend fun downloadFile(
        @Header("Authorization") header: String?,
        @Url fileUrl: String?,
        @Header("Range") range: String? = null,
        @Header("If-Range") ifRange: String? = null,
        @Tag noNetworkRetry: NoNetworkRetry? = null
    ): Response<ResponseBody>

    @GET
    suspend fun getDocuments(@Header("Authorization") header: String?, @Url url: String?): Response<DocumentResponse>

    @GET
    suspend fun getJsonObject(@Header("Authorization") header: String?, @Url url: String?): Response<JsonObject>

    @POST
    suspend fun postDoc(@Header("Authorization") header: String?, @Header("Content-Type") c: String?, @Url url: String?, @Body s: JsonObject?): Response<JsonObject>

    @POST
    suspend fun postDocArray(@Header("Authorization") header: String?, @Header("Content-Type") c: String?, @Url url: String?, @Body s: JsonObject?): Response<JsonArray>

    @PUT
    suspend fun uploadResource(@HeaderMap headerMap: Map<String, String>, @Url url: String?, @Body body: RequestBody?): Response<JsonObject>

    @PUT
    suspend fun putDoc(@Header("Authorization") header: String?, @Header("Content-Type") c: String?, @Url url: String?, @Body s: JsonObject?): Response<JsonObject>

    @GET
    suspend fun checkVersion(@Url serverUrl: String?): Response<MyPlanet>

    @GET
    suspend fun getApkVersion(@Url url: String?): Response<ResponseBody>

    @GET
    suspend fun healthAccess(@Url url: String?): Response<ResponseBody>

    @GET
    suspend fun getChecksum(@Url url: String?): Response<ResponseBody>

    @GET
    suspend fun isPlanetAvailable(@Url serverUrl: String?): Response<ResponseBody>

    @POST
    suspend fun chatGpt(@Url url: String?, @Body requestBody: RequestBody?, @Header("Authorization") authorization: String? = null): Response<ChatResponse>

    @GET
    suspend fun checkAiProviders(@Url url: String?): Response<ResponseBody>

    @GET
    suspend fun getConfiguration(@Url url: String?, @Tag noNetworkRetry: NoNetworkRetry? = null): Response<JsonObject>
}
