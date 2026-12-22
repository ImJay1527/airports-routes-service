package pt.isep.sidis.airports.messaging.dlq;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** A3 WP3: operator procedure for the dead-letter queues (see docs/dlq-reprocessing.md). */
@RestController
@RequestMapping("/api/admin/dlq")
@PreAuthorize("hasRole('ADMIN')")
public class DeadLetterController {

    private final DeadLetterService deadLetters;

    public DeadLetterController(DeadLetterService deadLetters) {
        this.deadLetters = deadLetters;
    }

    @GetMapping("/{queue}")
    public ResponseEntity<List<DeadLetterService.DeadLetter>> inspect(@PathVariable String queue,
                                                                      @RequestParam(defaultValue = "20") int limit) {
        if (!DeadLetterService.DEAD_LETTER_QUEUES.contains(queue)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(deadLetters.peek(queue, limit));
    }

    @PostMapping("/{queue}/reprocess")
    public ResponseEntity<Map<String, Object>> reprocess(@PathVariable String queue,
                                                         @RequestParam(defaultValue = "100") int limit) {
        if (!DeadLetterService.DEAD_LETTER_QUEUES.contains(queue)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(Map.of("queue", queue, "reprocessed", deadLetters.reprocess(queue, limit)));
    }
}
