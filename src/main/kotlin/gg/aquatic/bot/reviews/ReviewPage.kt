package gg.aquatic.bot.reviews

import gg.aquatic.bot.reviews.store.ReviewCursor

/** One page of reviews, newest first; [next] is null on the last page. */
data class ReviewPage(val reviews: List<Review>, val next: ReviewCursor?)
