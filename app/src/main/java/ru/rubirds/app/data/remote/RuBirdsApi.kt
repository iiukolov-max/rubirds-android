package ru.rubirds.app.data.remote

import ru.rubirds.app.data.remote.dto.*
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query

interface RuBirdsApi {

    @GET("me")
    suspend fun getMe(
        @Header("Authorization") overrideAuth: String? = null,
    ): Response<MeResponseDto>

    @GET("catalogs")
    suspend fun getCatalogs(
        @Header("If-None-Match") ifNoneMatch: String? = null,
    ): Response<CatalogsResponseDto>

    @GET("observations")
    suspend fun getObservations(
        @Query("since") since: String? = null,
        @Query("limit") limit: Int = 200,
        @Query("offset") offset: Int = 0,
        @Query("id") id: String? = null,
        @Query("externalId") externalId: String? = null,
    ): ObservationsPageResponseDto

    @POST("observations")
    suspend fun saveObservationCard(
        @Body body: SaveCardRequestDto,
    ): SaveCardResponseDto

    @POST("observations/mark-delete")
    suspend fun markDeleteCard(
        @Body body: MarkDeleteRequestDto,
    ): MarkDeleteResponseDto

    @GET("stats")
    suspend fun getStats(
        @Query("year") year: Int? = null,
        @Query("regionPath[]") path: List<String> = emptyList(),
    ): StatsEnvelopeDto

    @GET("nearby")
    suspend fun getNearby(
        @Query("lat") lat: Double,
        @Query("lon") lon: Double,
        @Query("radiusKm") radiusKm: Int,
        @Query("days") days: Int,
        @Query("seasonMode") seasonMode: Int,
        @Query("includeHiddenSquares") includeHiddenSquares: Int = 1,
        @Query("regionName") regionName: String? = null,
        @Query("onlyMine") onlyMine: Int = 0,
        @Query("apiVersion") apiVersion: Int = 2,
        @Query("limit") limit: Int = 2000,
    ): NearbyEnvelopeDto

    @GET("map")
    suspend fun getMap(
        @Query("goal") goal: String? = null,
        @Query("regionName") regionName: String? = null,
        @Query("seasonMode") season: Int = 0,
        @Query("south") south: Double,
        @Query("north") north: Double,
        @Query("west") west: Double,
        @Query("east") east: Double,
        @Query("centerLat") centerLat: Double? = null,
        @Query("centerLon") centerLon: Double? = null,
        @Query("radiusKm") radiusKm: Int? = null,
        @Query("taxonCode") taxonCode: String? = null,
        @Query("dateFrom") dateFrom: String? = null,
        @Query("dateTo") dateTo: String? = null,
        @Query("onlyMine") onlyMine: Int = 0,
        @Query("includeHidden") includeHidden: Int = 1,
        @Query("limit") limit: Int = 300,
    ): MapEnvelopeDto

    @GET("nearby-observations")
    suspend fun getNearbyObservations(
        @Query("lat") lat: Double,
        @Query("lon") lon: Double,
        @Query("radiusKm") radiusKm: Int,
        @Query("days") days: Int,
        @Query("seasonMode") seasonMode: Int = 0,
        @Query("onlyMine") onlyMine: Int = 0,
        @Query("taxonCode") taxonCode: String? = null,
        @Query("goal") goal: String? = null,
        @Query("regionName") regionName: String? = null,
        @Query("south") south: Double? = null,
        @Query("north") north: Double? = null,
        @Query("west") west: Double? = null,
        @Query("east") east: Double? = null,
        @Query("sort") sort: String = "date",
        @Query("limit") limit: Int = 30,
        @Query("offset") offset: Int = 0,
    ): NearbyObservationsEnvelopeDto

    @GET("season-probs")
    suspend fun getSeasonProbs(
        @Query("regionName") regionName: String? = null,
        @Query("lat") lat: Double? = null,
        @Query("lon") lon: Double? = null,
        @Query("month") month: Int,
    ): SeasonProbsEnvelopeDto

    @GET("species-info")
    suspend fun getSpeciesInfo(
        @Query("taxonCode") taxonCode: String,
    ): SpeciesInfoEnvelopeDto
}
