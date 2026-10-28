package com.discussit.pages;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@Controller
public class PageController {

    static final String CSP = "default-src 'none'; style-src 'self' 'unsafe-inline'; img-src https:; "
            + "base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

    private final PageRepository pages;
    private final String appUrl;

    public PageController(PageRepository pages, @Value("${discussit.pages.app-url}") String appUrl) {
        this.pages = pages;
        this.appUrl = appUrl;
    }

    @GetMapping("/g/{guildId}")
    public String page(@PathVariable long guildId, Model model, HttpServletResponse response) {
        response.setHeader("Content-Security-Policy", CSP);
        response.setHeader("X-Content-Type-Options", "nosniff");
        return pages.findPublished(guildId).map(page -> {
            response.setHeader("Cache-Control", "public, max-age=60");
            model.addAttribute("page", page);
            model.addAttribute("joinUrl", page.inviteCode() == null ? null : appUrl + "/#invite=" + page.inviteCode());
            return "page";
        }).orElseGet(() -> {
            response.setStatus(HttpStatus.NOT_FOUND.value());
            return "not-found";
        });
    }
}
