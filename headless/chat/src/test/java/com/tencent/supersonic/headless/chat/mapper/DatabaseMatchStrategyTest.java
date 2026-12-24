package com.tencent.supersonic.headless.chat.mapper;

import com.tencent.supersonic.headless.api.pojo.SchemaElement;
import com.tencent.supersonic.headless.api.pojo.SchemaMapInfo;
import com.tencent.supersonic.headless.api.pojo.enums.MapModeEnum;
import com.tencent.supersonic.headless.api.pojo.request.QueryNLReq;
import com.tencent.supersonic.headless.chat.ChatQueryContext;
import com.tencent.supersonic.headless.chat.knowledge.DatabaseMapResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DatabaseMatchStrategyTest {

    private DatabaseMatchStrategy strategy;
    private ChatQueryContext context;

    private static SchemaElement element(long id, long dataSetId, String name) {
        return SchemaElement.builder().id(id).dataSetId(dataSetId).name(name).build();
    }

    @SuppressWarnings("unchecked")
    private <T> void setThreadLocal(String fieldName, T value) throws Exception {
        Field field = DatabaseMatchStrategy.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        ((ThreadLocal<T>) field.get(strategy)).set(value);
    }

    @BeforeEach
    void setUp() throws Exception {
        strategy = new DatabaseMatchStrategy();
        MapperConfig mapperConfig = mock(MapperConfig.class);
        when(mapperConfig.getParameterValue(MapperConfig.MAPPER_NAME_THRESHOLD))
                .thenReturn("0.3");
        when(mapperConfig.getParameterValue(MapperConfig.MAPPER_NAME_THRESHOLD_MIN))
                .thenReturn("0.25");
        strategy.mapperConfig = mapperConfig;

        QueryNLReq request = new QueryNLReq();
        request.setMapModeEnum(MapModeEnum.MODERATE);
        context = mock(ChatQueryContext.class);
        when(context.getMapInfo()).thenReturn(new SchemaMapInfo());
        when(context.getRequest()).thenReturn(request);

        setThreadLocal("allElements", List.of(element(1L, 1L, "revenue"),
                element(2L, 1L, "cost"), element(3L, 1L, "revenue growth")));
        setThreadLocal("nameToItems", null);
    }

    @Test
    void detectByStepKeepsContainmentAndSimilarityCriteria() {
        // "rev" is contained in "revenue" (similarity 4/7) and in
        // "revenue growth" (similarity 3/14, below the 0.25 threshold),
        // and is not contained in "cost" at all.
        List<DatabaseMapResult> results = strategy.detectByStep(context, Set.of(), "rev", 0);
        assertEquals(1, results.size());
        assertEquals("revenue", results.get(0).getName());
        assertEquals("rev", results.get(0).getDetectWord());
        assertTrue(results.get(0).getSimilarity() > 0.25);

        List<DatabaseMapResult> exact = strategy.detectByStep(context, Set.of(), "cost", 0);
        assertEquals(1, exact.size());
        assertEquals(1.0, exact.get(0).getSimilarity());

        assertTrue(strategy.detectByStep(context, Set.of(), "xyz", 0).isEmpty());
    }

    @Test
    void detectByStepStillFiltersByDataSet() {
        assertTrue(strategy.detectByStep(context, Set.of(2L), "rev", 0).isEmpty());
        assertEquals(1, strategy.detectByStep(context, Set.of(1L), "rev", 0).size());
    }

    @Test
    void detectByStepReusesPrebuiltNameIndex() throws Exception {
        // The index built once per mapping pass is authoritative for the span
        // tasks: an element present only in the index is matched, and elements
        // absent from the index are not rebuilt from allElements per span.
        SchemaElement profit = element(4L, 1L, "profit");
        setThreadLocal("nameToItems", Map.of("profit", Set.of(profit)));

        List<DatabaseMapResult> results = strategy.detectByStep(context, Set.of(), "pro", 0);
        assertEquals(1, results.size());
        assertEquals("profit", results.get(0).getName());
        assertTrue(strategy.detectByStep(context, Set.of(), "rev", 0).isEmpty());
    }
}
