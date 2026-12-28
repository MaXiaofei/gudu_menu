package com.gudu.xsd.prode2e;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

/** 不开开关，不写真实数据，不以管理端身份代替小程序家庭授权。 */
class GuduProdE2ECoverageNotebookTest extends ProdE2EBase {
    @Test void staleFamilyNeverGetsOrChangesNotebook() {
        var token = loginAdmin();
        var root = "/agent/notebook/";
        var headers = Map.of("X-Client","mp-weixin","X-Notebook-Family","-1");
        var status = exchange(token, root+"status",HttpMethod.GET,null,headers);
        if (status.path("code").asInt(-1)==0) assertThat(status.at("/data/enabled").isBoolean()).isTrue();
        var list = exchange(token,root+"list?kind=PERSONAL",HttpMethod.GET,null,headers);
        assertThat(list.path("code").asInt()).isNotZero();
        for (String path : List.of("advise","remember","propose","revise","decide","delete","edit","save")) {
            var reply = exchange(token,root+path,HttpMethod.POST,Map.of("id",-1,"version",-1),headers);
            assertThat(reply.path("code").asInt()).as(path).isNotZero();
        }
    }
}
