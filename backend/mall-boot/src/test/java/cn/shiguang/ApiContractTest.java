package cn.shiguang;

import cn.shiguang.common.ApiExceptionHandler;
import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Result;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 无需数据库，验证正常、参数错误和业务冲突时的客户端契约。 */
class ApiContractTest {
    @RestController
    static class Probe {
        @GetMapping("/probe")
        Result<Integer> probe(@RequestParam("qty") int qty) {
            if (qty < 1) throw new BusinessException(ErrorCode.CONFLICT);
            return Result.ok(qty);
        }
    }

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Probe())
            .setControllerAdvice(new ApiExceptionHandler()).build();

    @Test
    void success() throws Exception {
        mvc.perform(get("/probe?qty=2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").value(2));
    }

    @Test
    void invalidInput() throws Exception {
        mvc.perform(get("/probe?qty=bad")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001));
    }

    @Test
    void businessConflict() throws Exception {
        mvc.perform(get("/probe?qty=0")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(20001));
    }
}
