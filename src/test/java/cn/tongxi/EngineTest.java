package cn.tongxi;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static cn.tongxi.Json.*;

class EngineTest {
    final Catalog catalog=new Catalog();
    EngineTest() throws Exception{}
    @Test void originalCatalogAndRules() {
        assertEquals(6,catalog.topics.size());assertEquals(4,catalog.agents.size());
        var analysis=new Analyzer(catalog).analyze("我建议首先按成本和公平拆成三块，先试点30天。陈默，你怎么看？",catalog.topics.get(0));
        assertTrue(flag(analysis,"has_frame"));assertTrue(flag(analysis,"has_number"));assertEquals(List.of("silent"),analysis.get("mentions"));
    }
    @Test void scoringMatchesEveryPythonGoldenField() throws Exception {
        var fixtures=Json.MAPPER.readTree(getClass().getResourceAsStream("/legacy-scoring.json"));
        for(var fixture:fixtures) {
            var input=read(fixture.toString());var result=new Scoring(catalog).review(catalog.topics.get(0),list(input.get("turns")),map(input.get("state")));
            for(var turn:Json.<Map<String,Object>>list(input.get("turns")))if("user".equals(turn.get("speaker"))) {
                assertEquals(write(turn.get("an")),write(new Analyzer(catalog).analyze(str(turn,"text"),catalog.topics.get(0))));
            }
            var actual=Json.MAPPER.readTree(write(result));
            // JSON numeric node types differ between Python and Java; compare normalized JSON values.
            assertEquals(fixture.get("review").toString(),actual.toString());
            assertEquals(write(result),write(new Scoring(catalog).review(catalog.topics.get(0),list(input.get("turns")),map(input.get("state")))));
        }
    }
    @Test void schedulerProducesReproducibleRanking() {
        var state=obj("since_last",obj("sprinter",1,"analyst",1,"harmonizer",1,"silent",1),"last_speaker","sprinter","round",4,"total_rounds",16);
        var first=Scheduler.scores(catalog,state,"成本和数据",List.of("silent"),new Random(42));
        assertEquals(write(first),write(Scheduler.scores(catalog,state,"成本和数据",List.of("silent"),new Random(42))));
        assertEquals(4,first.size());
        var unmentioned=Scheduler.scores(catalog,state,"成本和数据",List.of(),new Random(42));
        double boosted=number(first.stream().filter(x->"silent".equals(x.get("id"))).findFirst().orElseThrow(),"score");
        double base=number(unmentioned.stream().filter(x->"silent".equals(x.get("id"))).findFirst().orElseThrow(),"score");
        assertEquals(2.8,boosted-base,.011);
    }
    @Test void unicodeLengthMatchesPython() {assertEquals(3,chars("你😀好"));assertEquals("你😀",cut("你😀好",2));}
}
