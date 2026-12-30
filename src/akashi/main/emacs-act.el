;;; One thing for Emacs to do. -*- lexical-binding: t -*-
;; Called by emacs.cljs with WHAT, and the name of a buffer, the number of a window or the
;; path of a file, whichever that needs. Emacs can't ask you anything meanwhile: whatever
;; it would ask about is left for you to do there. Returns the X window it was in, or nil.
(lambda (what name number path)
  (let* ((inhibit-interaction t)
         (inhibit-quit nil)
         (seen (seq-remove (lambda (f)
                             ;; a daemon's own, a popup, or one with only a minibuffer
                             (or (equal (terminal-name (frame-terminal f)) "initial_terminal")
                                 (frame-parent f)
                                 (eq 'only (frame-parameter f 'minibuffer))))
                           (frame-list)))
         (buffer (and name (or (get-buffer name) (error "That buffer is no longer open"))))
         (window (cond
                  (number
                   (or (seq-find (lambda (w)
                                   (string-match-p (format "\\`#<window %d\\_>" number)
                                                   (prin1-to-string w)))
                                 (apply #'append
                                        (mapcar (lambda (f) (window-list f 'no-minibuffer)) seen)))
                       (error "That window is no longer open")))
                  ((memq what '(go show open))
                   (let* ((frame (cond ((memq (selected-frame) seen) (selected-frame))
                                       (seen (car seen))
                                       (t (error "Emacs has no frame open"))))
                          (chosen (frame-selected-window frame))
                          (before (minibuffer-selected-window)))
                     ;; while you are asked something, that is where the question is
                     (cond ((not (window-minibuffer-p chosen)) chosen)
                           ((and before (eq frame (window-frame before))) before)
                           (t (frame-first-window frame))))))))
    (condition-case problem
        (pcase what
          ('save (with-current-buffer buffer (save-buffer)))
          ('close
           (when (and (buffer-file-name buffer) (buffer-modified-p buffer))
             (error "It has unsaved changes. Save it first"))
           (let* ((process (get-buffer-process buffer))
                  (asks (and process (process-query-on-exit-flag process))))
             (when asks (set-process-query-on-exit-flag process nil))
             (unwind-protect
                 (unless (kill-buffer buffer) (error "Emacs kept it open"))
               (when (and asks (buffer-live-p buffer) (process-live-p process))
                 (set-process-query-on-exit-flag process t)))))
          ('right (split-window window nil 'right))
          ('below (split-window window nil 'below))
          ('unsplit (delete-window window))
          ('show (set-window-buffer window buffer) (select-window window))
          ('open (set-window-buffer window (find-file-noselect path)))
          ('go nil))
      (inhibited-interaction
       (error "Emacs has a question about that. Do it there")))
    (when (memq what '(go open))
      (select-frame-set-input-focus (window-frame window))
      (select-window window))
    (and window (window-live-p window)
         (frame-parameter (window-frame window) 'outer-window-id))))
