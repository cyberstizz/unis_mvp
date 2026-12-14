package com.unis.entity;

import com.fasterxml.jackson.annotation.JsonBackReference;
import com.fasterxml.jackson.annotation.JsonManagedReference;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Where;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "comments")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Where(clause = "deleted_at IS NULL") // Soft delete filter
public class Comment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "comment_id")
    private UUID commentId;

    // Exactly one of song / video is set (enforced by DB CHECK constraint).
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "song_id")
    @JsonBackReference("song-comments")
    private Song song;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "video_id")
    @JsonBackReference("video-comments")
    private Video video;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "parent_comment_id")
    @JsonBackReference("parent-replies")
    private Comment parentComment;

    @OneToMany(mappedBy = "parentComment", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @JsonManagedReference("parent-replies")
    @Where(clause = "deleted_at IS NULL")
    @OrderBy("createdAt ASC")
    private List<Comment> replies = new ArrayList<>();

    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String content;

    // ★ Moments (Dec 2026): the second of the song this comment was written
    // at, when the listener had Moments on in Now Playing. Null otherwise
    // (older comments, replies, video comments).
    @Column(name = "position_seconds")
    private Integer positionSeconds;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }

    // Helper method to get song ID without loading the full song
    @JsonProperty("songId")
    public UUID getSongId() {
        return song != null ? song.getSongId() : null;
    }

    // Helper method to get video ID without loading the full video
    @JsonProperty("videoId")
    public UUID getVideoId() {
        return video != null ? video.getVideoId() : null;
    }

    // Helper method to get parent comment ID
    @JsonProperty("parentCommentId")
    public UUID getParentCommentId() {
        return parentComment != null ? parentComment.getCommentId() : null;
    }

    // Helper to check if this is a reply
    @JsonProperty("isReply")
    public boolean isReply() {
        return parentComment != null;
    }

    // Helper to get reply count
    @JsonProperty("replyCount")
    public int getReplyCount() {
        return replies != null ? replies.size() : 0;
    }
}