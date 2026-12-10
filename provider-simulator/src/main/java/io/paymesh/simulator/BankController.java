package io.paymesh.simulator;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class BankController {

    public record ChargeRequest(String reference, long amountMinor, String currency) {
    }

    public record StateResponse(Bank.State state) {
    }

    private final Banks banks;

    BankController(Banks banks) {
        this.banks = banks;
    }

    @PostMapping("/providers/{code}/charges")
    public ResponseEntity<StateResponse> charge(@PathVariable String code, @RequestBody ChargeRequest request)
            throws InterruptedException {
        Bank.Reply reply = bank(code).charge(request.reference(), request.amountMinor());
        Thread.sleep(reply.delayMs());
        if (reply.error()) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
        return ResponseEntity.ok(new StateResponse(reply.state()));
    }

    @GetMapping("/providers/{code}/charges/{reference}")
    public StateResponse status(@PathVariable String code, @PathVariable String reference) {
        return new StateResponse(bank(code).status(reference));
    }

    @PostMapping("/providers/{code}/charges/{reference}/void")
    public StateResponse voidReference(@PathVariable String code, @PathVariable String reference) {
        return new StateResponse(bank(code).voidReference(reference));
    }

    @GetMapping("/providers/{code}/settlements")
    public Map<String, List<Bank.Settlement>> settlements(@PathVariable String code) {
        return Map.of("items", bank(code).settlements());
    }

    @PostMapping("/providers/{code}/charges/{reference}/tamper")
    public void tamper(@PathVariable String code, @PathVariable String reference, @RequestParam long amountMinor) {
        if (!bank(code).tamper(reference, amountMinor)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no such settlement");
        }
    }

    @GetMapping("/providers/{code}/health")
    public Map<String, Boolean> health(@PathVariable String code) {
        return Map.of("available", bank(code).available());
    }

    @PutMapping("/providers/{code}/behaviour")
    public void configure(@PathVariable String code, @RequestBody Bank.Behaviour behaviour) {
        bank(code).configure(behaviour);
    }

    @PostMapping("/providers/{code}/failure")
    public void fail(@PathVariable String code, @RequestParam(defaultValue = "DOWN") Bank.Failure mode) {
        bank(code).fail(mode);
    }

    @PostMapping("/providers/{code}/recovery")
    public void recover(@PathVariable String code) {
        bank(code).recover();
    }

    @PostMapping("/reset")
    public void reset() {
        banks.byCode().values().forEach(Bank::recover);   // charges are kept
    }

    private Bank bank(String code) {
        Bank bank = banks.byCode().get(code);
        if (bank == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown provider");
        }
        return bank;
    }
}
