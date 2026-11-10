package com.duanju.player.core.nativeapi

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DramaMetadataTest {
    @Test fun categoriesSupportEncodedArrayAndDoNotIncludeRoutingOrNullValues() {
        val source = JSONObject().put("category_schema", """[{"name":"玄幻","schema":"bad://ignored"},{"name":"3D"},{"name":null},{"name":"玄幻"}]""")
        assertEquals(listOf("玄幻", "3D"), DramaMetadata.categories(source))
        assertTrue(DramaMetadata.categories(source.put("category_schema", "malformed")).isEmpty())
    }
    @Test fun positiveSeriesStatsOnlyAndServerLabelsTakePriority() {
        val video = JSONObject("""{"followed_cnt":1735000,"digg_cnt":0,
            "secondary_infos":[{"content":"173.5万收藏"},{"content":"第14季"}],
            "video_list":[{"digged_count":999999}]}""")
        assertEquals(listOf("173.5万收藏"), DramaMetadata.detailStats(video))
        video.put("digg_cnt", 4407000)
        assertEquals(listOf("173.5万收藏", "440.7万次点赞"), DramaMetadata.detailStats(video))
        assertTrue(DramaMetadata.detailStats(JSONObject()).isEmpty())
    }
    @Test fun scoreAndHeatMissingValuesStayBlank() {
        assertEquals("", DramaMetadata.detailScore(JSONObject()))
        assertEquals("", DramaMetadata.detailHeat(JSONObject().put("hot_score", 0)))
        assertEquals("5720万热度", DramaMetadata.detailHeat(JSONObject("""{"series_sub_title_list":["红果热度值5720万"]}""")))
        assertEquals("9.5", DramaMetadata.detailScore(JSONObject("""{"secondary_infos":[{"content":"评分9.5"}]}""")))
        assertEquals("8.3", DramaMetadata.detailScore(JSONObject().put("score", "8.3")))
    }
}
