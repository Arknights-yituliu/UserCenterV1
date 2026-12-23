package com.orange.controller.user;

import com.orange.common.context.UserContext;
import com.orange.common.util.Result;
import com.orange.controller.GameDataResponse;
import com.orange.entity.dto.efplayer.EfGachaIncomeEntry;
import com.orange.entity.dto.efplayer.EfGachaIncomeSaveRequest;
import com.orange.service.EfGachaIncomeService;
import com.orange.service.EfIncomeSync;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 按已绑定的国服角色同步货币流水。时间为 Unix 毫秒。 */
@RestController
@RequestMapping("/user/ef-gacha-income")
public class EfGachaIncomeController {
    private final EfGachaIncomeService service;

    private final EfIncomeSync sync;

    public EfGachaIncomeController(EfGachaIncomeService service, EfIncomeSync sync) {
        this.sync = sync;
        this.service = service;
    }

    @GetMapping("/status")
    public Result<EfIncomeSync.Status> status(@RequestParam String id) {
        return Result.success(sync.status(UserContext.requireUid(), id));
    }

    @PostMapping("/save")
    public Result<Integer> save(@Valid @RequestBody EfGachaIncomeSaveRequest request) {
        return Result.success(service.save(UserContext.requireUid(), request));
    }

    @GetMapping("/keys")
    public ResponseEntity<Result<List<String>>> keys(
            @RequestParam String roleId, @RequestParam String serverId) {
        return GameDataResponse.ok(service.keys(UserContext.requireUid(), roleId, serverId));
    }

    @GetMapping
    public ResponseEntity<Result<List<EfGachaIncomeEntry>>> read(
            @RequestParam String roleId, @RequestParam String serverId) {
        return GameDataResponse.ok(service.read(UserContext.requireUid(), roleId, serverId));
    }
}
