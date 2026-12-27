package ru.rubirds.app.data.remote.dto

import kotlinx.serialization.Serializable

@Serializable
data class ApiErrorDto(
    val current: ServerCardDto? = null,
    val ok: Boolean = false,
    val errorCode: String = "",
    val error: String = "",
    val row: Int? = null,
    val field: String? = null,
)

@Serializable
data class MeResponseDto(
    val cardVersions: Boolean = false,
    val targetedCardLookup: Boolean = false,
    val gpsInHeaderV1: Boolean = false,
    val rowMappingV1: Boolean = false,
    val commonGpsUpdateV1: Boolean = false,
    val ok: Boolean = false,
    val principal: String = "",
    val login: String = "",
    val observerCode: String = "",
    val observerName: String = "",
    val isOrnithologist: Boolean = false,
    val isAdmin: Boolean = false,
    val canWrite: Boolean = true,
    val serverTime: String = "",
    val errorCode: String = "",
    val error: String = "",
)

@Serializable
data class CatalogsResponseDto(
    val regionalStatusVersion: Int = 0,
    val ok: Boolean = true,
    val generatedAt: String = "",
    val taxons: List<TaxonDto> = emptyList(),
    val regions: List<RegionDto> = emptyList(),
    val biotopes: List<BiotopeDto> = emptyList(),
    val weather: List<WeatherDto> = emptyList(),
    val breedingCriteria: List<BreedingCriterionDto> = emptyList(),
    val checklists: List<RegionalChecklistDto> = emptyList(),
)

@Serializable
data class TaxonDto(
    val isHybridComplex: Boolean? = null,
    val code: String = "",
    val parentCode: String = "",
    val isFolder: Boolean = false,
    val ru: String = "",
    val lat: String = "",
    val guid: String = "",
    val rarity: String = "",
    val gbifKey: Long = 0L,
    val thumb: String? = null,
)

@Serializable
data class RegionDto(
    val code: String = "",
    val parentCode: String = "",
    val name: String = "",
    val regionCode: String = "",
    val osmId: String = "",
)

@Serializable
data class BiotopeDto(
    val code: String = "",
    val parentCode: String = "",
    val isFolder: Boolean = false,
    val name: String = "",
)

@Serializable
data class WeatherDto(
    val code: String = "",
    val name: String = "",
)

@Serializable
data class BreedingCriterionDto(
    val code: String = "",
    val parentCode: String = "",
    val isFolder: Boolean = false,
    val criterionCode: String = "",
    val name: String = "",
    val en: String = "",
)

@Serializable
data class RegionalChecklistDto(
    val regionCode: String = "",
    val items: List<RegionalChecklistItemDto> = emptyList(),
)

@Serializable
data class RegionalChecklistItemDto(
    val isIntroduced: Boolean = false,
    val taxonCode: String = "",
    val frequency: Double = 0.0,
)

@Serializable
data class ObservationsPageResponseDto(
    val ok: Boolean = true,
    val targeted: Boolean = false,
    val matchState: String = "",
    val total: Int = 0,
    val offset: Int = 0,
    val limit: Int = 200,
    val serverTime: String = "",
    val items: List<ServerCardDto> = emptyList(),
)

@Serializable
data class ServerCardDto(
    val id: String = "",
    val number: String = "",
    val externalId: String = "",
    val date: String = "",
    val version: String = "",
    val modifiedAt: String = "",
    val posted: Boolean = false,
    val deletionMark: Boolean = false,
    val regionCode: String = "",
    val biotopeCode: String = "",
    val weatherCode: String = "",
    val route: String = "",
    val comment: String = "",
    val routeLengthKm: Double = 0.0,
    val temperature: Double = 0.0,
    val fullList: Boolean = false,
    val hideGps: Boolean = false,
    val noGbif: Boolean = false,
    val useTrack: Boolean = false,
    val feeder: Boolean = false,
    val temporarilyHidden: Boolean = false,
    val gpsInHeader: Boolean? = null,
    val observers: List<String> = emptyList(),
    val observations: List<ServerObservationDto>? = null,
    val track: List<ServerTrackPointDto>? = null,
)

@Serializable
data class ServerObservationDto(
    val rowIndex: Int? = null,
    val taxonCode: String = "",
    val ru: String = "",
    val lat: String = "",
    val count: Int = 1,
    val note: String = "",
    val gps: String = "",
    val time: String = "",
    val criterionCode: String = "",
    val biotopeCode: String = "",
    val notWild: Boolean = false,
)

@Serializable
data class ServerTrackPointDto(
    val dt: String = "",
    val gps: String = "",
)

@Serializable
data class SaveCardRequestDto(
    val expectedVersion: String = "",
    val id: String = "",
    val externalId: String = "",
    val date: String,
    val regionCode: String = "",
    val biotopeCode: String = "",
    val weatherCode: String = "",
    val route: String = "",
    val comment: String = "",
    val routeLengthKm: Double = 0.0,
    val temperature: Double = 0.0,
    val fullList: Boolean = false,
    val hideGps: Boolean = false,
    val noGbif: Boolean = false,
    val useTrack: Boolean = false,
    val feeder: Boolean = false,
    val gpsInHeader: Boolean? = null,
    val rowMappingV1: Boolean = false,
    val updateCommonGps: Boolean = false,
    val newCommonGps: String = "",
    val observers: List<String> = emptyList(),
    val observations: List<SaveObservationRequestDto> = emptyList(),
    val track: List<ServerTrackPointDto> = emptyList(),
    val replaceTrack: Boolean = false,
)

@Serializable
data class SaveObservationRequestDto(
    val clientRowId: String = "",
    val isNew: Boolean = false,
    val sourceRowIndex: Int? = null,
    val taxonCode: String,
    val taxonGuid: String = "",
    val count: Int = 1,
    val note: String = "",
    val gps: String = "",
    val time: String = "",
    val criterionCode: String = "",
    val biotopeCode: String = "",
    val notWild: Boolean = false,
)

@Serializable
data class RowMappingEntryDto(
    val clientRowId: String = "",
    val rowIndex: Int = 0,
)

@Serializable
data class SaveCardResponseDto(
    val ok: Boolean = false,
    val id: String = "",
    val number: String = "",
    val externalId: String = "",
    val posted: Boolean = false,
    val deletionMark: Boolean = false,
    val version: String = "",
    val modifiedAt: String = "",
    val trackPoints: Int = 0,
    val gpsInHeader: Boolean? = null,
    val rowMapping: List<RowMappingEntryDto>? = null,
    val errorCode: String = "",
    val error: String = "",
)

@Serializable
data class MarkDeleteRequestDto(
    val expectedVersion: String = "",
    val id: String = "",
    val externalId: String = "",
    val number: String = "",
    val date: String = "",
)

@Serializable
data class MarkDeleteResponseDto(
    val ok: Boolean = false,
    val id: String = "",
    val number: String = "",
    val externalId: String = "",
    val deletionMark: Boolean = false,
    val posted: Boolean = false,
    val version: String = "",
    val modifiedAt: String = "",
    val errorCode: String = "",
    val error: String = "",
)

@Serializable
data class StatsEnvelopeDto(
    val ok: Boolean = true,
    val data: StatsDataDto = StatsDataDto(),
)

@Serializable
data class StatsDataDto(
    val filterVersion: Int = 0,
    val found: Boolean = false,
    val snapshotAt: String? = null,
    val lifeCount: Int = 0,
    val yearCount: Int = 0,
    val club400Count: Int = 0,
    val totalCards: Int = 0,
    val totalEncounters: Int = 0,
    val lifeSpeciesCodes: List<String> = emptyList(),
    val yearSpeciesCodes: List<String> = emptyList(),
    val byYear: List<YearStatDto> = emptyList(),
    val byCountry: List<PlaceStatDto> = emptyList(),
    val byRegion: List<PlaceStatDto> = emptyList(),
    val speciesTimeline: List<SpeciesTimelineDto> = emptyList(),
)

@Serializable
data class YearStatDto(
    val year: Int = 0,
    val speciesCount: Int = 0,
    val newLifersCount: Int = 0,
    val cardsCount: Int = 0,
)

@Serializable
data class PlaceStatDto(
    val name: String = "",
    val speciesCount: Int = 0,
)

@Serializable
data class SpeciesTimelineDto(
    val taxonCode: String = "",
    val firstDate: String = "",
    val lastDate: String = "",
    val encounters: Int = 0,
)

@Serializable
data class NearbyEnvelopeDto(
    val ok: Boolean = true,
    val data: NearbyDataDto = NearbyDataDto(),
)

@Serializable
data class NearbyDataDto(
    val periodVersion: Int = 0,
    val apiVersion: Int = 1,
    val snapshotId: String = "",
    val radiusKm: Double = 30.0,
    val days: Int = 30,
    val seasonMode: Boolean = false,
    val observerMatched: Boolean = false,
    val totalSpecies: Int = 0,
    val totalObservations: Int = 0,
    val species: List<NearbySpeciesDto> = emptyList(),
    val hotspots: List<NearbyHotspotDto> = emptyList(),
)

@Serializable
data class SquareBoxDto(
    val s: Double = 0.0,
    val n: Double = 0.0,
    val w: Double = 0.0,
    val e: Double = 0.0,
)

@Serializable
data class NearbySpeciesDto(
    val taxonCode: String = "",
    val ru: String = "",
    val lat: String = "",
    val thumb: String? = null,
    val encounters: Int = 0,
    val lastDate: String = "",
    val minDistKm: Double? = null,
    val nearestLat: Double? = null,
    val nearestLon: Double? = null,
    val sampleCardNumber: String = "",
    val isHidden: Boolean = false,
    val squareBox: SquareBoxDto? = null,
    val centerLat: Double? = null,
    val centerLon: Double? = null,
    val isLifer: Boolean = false,
    val isYearTarget: Boolean = false,
    val isRegionTarget: Boolean = false,
)

@Serializable
data class NearbyHotspotTargetDto(
    val taxonCode: String = "",
    val ru: String = "",
    val lat: String = "",
    val isLifer: Boolean = false,
)

@Serializable
data class NearbyHotspotDto(
    val speciesCodes: List<String> = emptyList(),
    val missingRegionCount: Int = 0,
    val guid: String = "",
    val title: String = "",
    val region: String = "",
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val distKm: Double = 0.0,
    val totalSpecies: Int = 0,
    val observationsCount: Int = 0,
    val missingLiferCount: Int = 0,
    val missingYearCount: Int = 0,
    val topTargets: List<NearbyHotspotTargetDto> = emptyList(),
)

@Serializable
data class MapEnvelopeDto(
    val ok: Boolean = true,
    val data: MapDataDto = MapDataDto(),
)

@Serializable
data class MapDataDto(
    val periodVersion: Int = 0,
    val points: List<MapClusterPointDto> = emptyList(),
    val hiddenSquares: List<HiddenSquareDto> = emptyList(),
    val hotspots: List<MapHotspotDto> = emptyList(),
)

@Serializable
data class MapClusterPointDto(
    val names: List<String> = emptyList(),
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val observationsCount: Int = 0,
    val speciesCount: Int = 0,
    val cardsCount: Int = 0,
    val lastDate: String = "",
    val sampleCardNumber: String = "",
    val bounds: SquareBoxDto? = null,
)

@Serializable
data class NearbyObservationsEnvelopeDto(
    val ok: Boolean = true,
    val data: NearbyObservationsPageDto = NearbyObservationsPageDto(),
)

@Serializable
data class NearbyObservationsPageDto(
    val total: Int = 0,
    val offset: Int = 0,
    val limit: Int = 30,
    val hasMore: Boolean = false,
    val items: List<NearbyObservationItemDto> = emptyList(),
)

@Serializable
data class NearbyObservationItemDto(
    val id: String = "",
    val cardNumber: String = "",
    val taxonCode: String = "",
    val ru: String = "",
    val latName: String = "",
    val date: String = "",
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val distKm: Double = 0.0,
    val cardUrl: String = "",
)

@Serializable
data class HiddenSquareDto(
    val s: Double = 0.0,
    val n: Double = 0.0,
    val w: Double = 0.0,
    val e: Double = 0.0,
    val observationsCount: Int = 0,
    val speciesCount: Int = 0,
    val lastDate: String = "",
)

@Serializable
data class MapHotspotDto(
    val guid: String = "",
    val title: String = "",
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val totalSpecies: Int = 0,
)

@Serializable
data class SeasonProbsEnvelopeDto(
    val ok: Boolean = true,
    val data: SeasonProbsDataDto = SeasonProbsDataDto(),
)

@Serializable
data class SeasonProbsDataDto(
    val month: Int = 1,
    val items: List<SeasonProbItemDto> = emptyList(),
)

@Serializable
data class SeasonProbItemDto(
    val taxonCode: String = "",
    val score: Double = 0.0,
    val monthEncounters: Int = 0,
)

@Serializable
data class SpeciesInfoEnvelopeDto(
    val ok: Boolean = true,
    val data: SpeciesInfoDataDto = SpeciesInfoDataDto(),
)

@Serializable
data class SpeciesInfoDataDto(
    val found: Boolean = false,
    val taxonCode: String = "",
    val ru: String = "",
    val lat: String = "",
    val thumb: String? = null,
    val totalEncounters: Int = 0,
    val byMonth: List<Int> = emptyList(),
)
