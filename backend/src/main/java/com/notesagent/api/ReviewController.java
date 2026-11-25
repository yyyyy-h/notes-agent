package com.notesagent.api;

import com.notesagent.review.ReviewService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 复盘周报（只读，确定性统计）。 */
@RestController
@RequestMapping("/api/review")
public class ReviewController {

    private final ReviewService review;

    public ReviewController(ReviewService review) {
        this.review = review;
    }

    @GetMapping("/weekly")
    public Map<String, Object> weekly() {
        return review.weekly();
    }
}
