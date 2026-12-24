package com.tencent.supersonic.headless.chat.mapper;

import com.tencent.supersonic.headless.api.pojo.SchemaElement;
import com.tencent.supersonic.headless.api.pojo.SchemaElementMatch;
import com.tencent.supersonic.headless.api.pojo.response.S2Term;
import com.tencent.supersonic.headless.chat.ChatQueryContext;
import com.tencent.supersonic.headless.chat.knowledge.DatabaseMapResult;
import com.tencent.supersonic.headless.chat.utils.EditDistanceUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * DatabaseMatchStrategy uses SQL LIKE operator to match schema elements. It currently supports
 * fuzzy matching against names and aliases.
 */
@Service
@Slf4j
public class DatabaseMatchStrategy extends SingleMatchStrategy<DatabaseMapResult> {

    private ThreadLocal<List<SchemaElement>> allElements = ThreadLocal.withInitial(ArrayList::new);

    private ThreadLocal<Map<String, Set<SchemaElement>>> nameToItems = new ThreadLocal<>();

    @Override
    public Map<MatchText, List<DatabaseMapResult>> match(ChatQueryContext chatQueryContext,
            List<S2Term> terms, Set<Long> detectDataSetIds) {
        List<SchemaElement> schemaElements = getSchemaElements(chatQueryContext);
        allElements.set(schemaElements);
        // Build the name index once per mapping pass. detectByStep runs once per
        // candidate span (potentially thousands of tasks), so rebuilding it there
        // repeats the same work for every span.
        nameToItems.set(getNameToItems(schemaElements));
        return super.match(chatQueryContext, terms, detectDataSetIds);
    }

    public List<DatabaseMapResult> detectByStep(ChatQueryContext chatQueryContext,
            Set<Long> detectDataSetIds, String detectSegment, int offset) {
        if (StringUtils.isBlank(detectSegment)) {
            return new ArrayList<>();
        }

        Double metricDimensionThresholdConfig = getThreshold(chatQueryContext);
        Map<String, Set<SchemaElement>> items = nameToItems.get();
        if (items == null) {
            items = getNameToItems(allElements.get());
        }
        List<DatabaseMapResult> results = new ArrayList<>();
        for (Entry<String, Set<SchemaElement>> entry : items.entrySet()) {
            String name = entry.getKey();
            // Containment is a required acceptance criterion and is far cheaper
            // than edit distance: check it first so spans that cannot match a
            // name never pay for the similarity computation.
            if (!name.contains(detectSegment)) {
                continue;
            }
            double similarity = EditDistanceUtils.getSimilarity(detectSegment, name);
            if (similarity < metricDimensionThresholdConfig) {
                continue;
            }
            Set<SchemaElement> schemaElements = entry.getValue();
            if (!CollectionUtils.isEmpty(detectDataSetIds)) {
                schemaElements = schemaElements.stream().filter(
                        schemaElement -> detectDataSetIds.contains(schemaElement.getDataSetId()))
                        .collect(Collectors.toSet());
            }
            for (SchemaElement schemaElement : schemaElements) {
                DatabaseMapResult databaseMapResult = new DatabaseMapResult();
                databaseMapResult.setDetectWord(detectSegment);
                databaseMapResult.setName(schemaElement.getName());
                databaseMapResult.setSimilarity(similarity);
                databaseMapResult.setSchemaElement(schemaElement);
                results.add(databaseMapResult);
            }
        }
        return results;
    }

    private List<SchemaElement> getSchemaElements(ChatQueryContext chatQueryContext) {
        List<SchemaElement> allElements = new ArrayList<>();
        allElements.addAll(chatQueryContext.getSemanticSchema().getDimensions());
        allElements.addAll(chatQueryContext.getSemanticSchema().getMetrics());
        return allElements;
    }

    @Override
    public Function<Supplier<List<DatabaseMapResult>>, Supplier<List<DatabaseMapResult>>> taskDecorator() {
        List<SchemaElement> schemaElements = allElements.get();
        if (CollectionUtils.isEmpty(schemaElements)) {
            return null;
        }
        Map<String, Set<SchemaElement>> items = nameToItems.get();
        return (t) -> (Supplier<List<DatabaseMapResult>>) () -> {
            try {
                allElements.set(schemaElements);
                nameToItems.set(items);
                return t.get();
            } finally {
                allElements.remove();
                nameToItems.remove();
            }
        };
    }

    private Double getThreshold(ChatQueryContext chatQueryContext) {
        Double threshold =
                Double.valueOf(mapperConfig.getParameterValue(MapperConfig.MAPPER_NAME_THRESHOLD));
        Double minThreshold = Double
                .valueOf(mapperConfig.getParameterValue(MapperConfig.MAPPER_NAME_THRESHOLD_MIN));

        Map<Long, List<SchemaElementMatch>> modelElementMatches =
                chatQueryContext.getMapInfo().getDataSetElementMatches();

        boolean existElement = modelElementMatches.entrySet().stream()
                .anyMatch(entry -> entry.getValue().size() >= 1);

        if (!existElement) {
            threshold = threshold / 2;
            log.debug("ModelElementMatches:{},not exist Element threshold reduce by half:{}",
                    modelElementMatches, threshold);
        }
        return getThreshold(threshold, minThreshold,
                chatQueryContext.getRequest().getMapModeEnum());
    }

    private Map<String, Set<SchemaElement>> getNameToItems(List<SchemaElement> models) {
        return models.stream().collect(Collectors.toMap(SchemaElement::getName, a -> {
            Set<SchemaElement> result = new HashSet<>();
            result.add(a);
            return result;
        }, (k1, k2) -> {
            k1.addAll(k2);
            return k1;
        }));
    }
}
