FROM nginxinc/nginx-unprivileged:1.29-alpine
RUN rm -f /etc/nginx/conf.d/default.conf
COPY nginx.conf /etc/nginx/templates/default.conf.template
COPY index.html app.js voice-client.js media-config.json styles.css /usr/share/nginx/html/
EXPOSE 8080
