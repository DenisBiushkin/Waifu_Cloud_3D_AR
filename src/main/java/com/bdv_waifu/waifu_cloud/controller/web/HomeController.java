package com.bdv_waifu.waifu_cloud.controller.web;

import com.bdv_waifu.waifu_cloud.service.ShareService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@RequiredArgsConstructor
@Controller
public class HomeController {
	private final ShareService shares;

	@GetMapping("/")
	public String index(Model model) {
		// Шаблон всегда читает атрибут shareToken (null — режим владельца).
		model.addAttribute("shareToken", null);
		model.addAttribute("figureName", null);
		model.addAttribute("mock", false);
		return "index";
	}

	/** Guest view of a shared figure: the same page with the share token exposed. */
	@GetMapping("/f/{shareToken}")
	public String share(@PathVariable String shareToken, Model model) {
		var view = shares.resolve(shareToken);
		model.addAttribute("shareToken", view.token());
		model.addAttribute("figureName", view.figureName());
		model.addAttribute("mock", view.mock());
		return "index";
	}
}
