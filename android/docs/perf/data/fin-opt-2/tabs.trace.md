trace window: 5370 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      34.8     0.43     1.44
input                                                    81      16.0     0.20     0.29
VRI[MainActivity]                                        81      15.8     0.20     0.28
traversal                                                80      12.9     0.16     1.08
draw-VRI[MainActivity]                                   80      12.3     0.15     1.06
AndroidOwner:onTouch                                     98      11.1     0.11     0.37
Record View#draw()                                       80       8.8     0.11     1.02
AndroidOwner:draw                                        79       7.2     0.09     0.96
animation                                                79       5.4     0.07     0.18
postAndWait                                              80       3.0     0.04     0.09
Choreographer#scheduleVsyncLocked                        82       1.1     0.01     0.02
AndroidOwner:measureAndLayout                            16       0.9     0.06     0.11
deliverInputEvent src=0x# eventTimeNano=# id=0xcf29c      1       0.6     0.61     0.61
ViewPostImeInputStage id=0xcf29c8fa                       1       0.5     0.54     0.54
deliverInputEvent src=0x# eventTimeNano=# id=0xfff8a      1       0.4     0.41     0.41
deliverInputEvent src=0x# eventTimeNano=# id=0xd#         2       0.4     0.18     0.20
ViewPostImeInputStage id=0xfff8a7e1                       1       0.4     0.36     0.36
Choreographer#onVsync                                    81       0.4     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xd63b#      1       0.4     0.36     0.36
ViewPostImeInputStage id=0xd63b#                          1       0.3     0.33     0.33
ViewPostImeInputStage id=0xd#                             2       0.3     0.16     0.18
deliverInputEvent src=0x# eventTimeNano=# id=0xfd80b      1       0.3     0.32     0.32
ViewPostImeInputStage id=0xfd80bde0                       1       0.3     0.30     0.30
deliverInputEvent src=0x# eventTimeNano=# id=0xf#         2       0.3     0.14     0.16
Compose:onPositionedCallbacks                            16       0.3     0.02     0.04
deliverInputEvent src=0x# eventTimeNano=# id=0xe#         1       0.3     0.28     0.28
deliverInputEvent src=0x# eventTimeNano=# id=0xd1c#e      1       0.3     0.27     0.27
ViewPostImeInputStage id=0xe#                             1       0.3     0.26     0.26
deliverInputEvent src=0x# eventTimeNano=# id=0xf1fde      1       0.3     0.25     0.25
ViewPostImeInputStage id=0xf#                             2       0.3     0.13     0.13
deliverInputEvent src=0x# eventTimeNano=# id=0xc3afb      1       0.2     0.25     0.25
deliverInputEvent src=0x# eventTimeNano=# id=0xfa9c#      1       0.2     0.25     0.25
ViewPostImeInputStage id=0xd1c#e                          1       0.2     0.25     0.25
deliverInputEvent src=0x# eventTimeNano=# id=0xf#a5       1       0.2     0.24     0.24
ViewPostImeInputStage id=0xf1fde48c                       1       0.2     0.23     0.23
ViewPostImeInputStage id=0xc3afbad9                       1       0.2     0.23     0.23
ViewPostImeInputStage id=0xfa9c#                          1       0.2     0.22     0.22
deliverInputEvent src=0x# eventTimeNano=# id=0xe04a4      1       0.2     0.22     0.22
deliverInputEvent src=0x# eventTimeNano=# id=0xc77a#      1       0.2     0.21     0.21
ViewPostImeInputStage id=0xf#a5                           1       0.2     0.21     0.21

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               80     494.4     6.18    28.39
Drawing  0.00  0.00 #.00 #.00                            79     488.4     6.18    28.32
eglSwapBuffersWithDamageKHR                              79     439.3     5.56    27.64
egl::Surface::swapWithDamage                             79     438.8     5.56    27.64
WindowSurfaceVk::swapImpl                                79     438.5     5.55    27.63
WindowSurfaceVk::present                                 79     438.3     5.55    27.63
QueuePresentKHR                                          79     434.7     5.50    27.43
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    288      18.1     0.06     0.35
flush commands                                           79      17.5     0.22     0.51
~GraphicBuffer                                           79      16.0     0.20     0.40
freeBuffer                                               79      15.9     0.20     0.40
flush layers                                             65      13.8     0.21     0.32
queueBuffer                                             158       9.5     0.06     0.16
PathStencilCoverOp                                      288       6.4     0.02     0.09
Renderer::flushRenderPassCommands                       288       5.1     0.02     0.16
RenderPassCommandBufferHelper::flushToPrimary           288       4.8     0.02     0.16
ContextVk::flushAndSubmitCommands                       288       4.6     0.02     0.20
drawLayer [AndroidEdgeEffectOverscrollEffect] #.0 x      65       4.3     0.07     0.11
SecondaryCommandBuffer::executeCommands                 432       4.1     0.01     0.15
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    288       4.0     0.01     0.04
FillRectOp                                             1036       3.7     0.00     0.03
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          79       3.6     0.05     0.07
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     79       3.1     0.04     0.06
CircularRRectOp                                         994       2.2     0.00     0.01
AtlasTextOp                                             618       2.1     0.00     0.02
DrawAtlasPathOp                                         636       1.8     0.00     0.01
syncFrameState                                           80       1.6     0.02     0.07
GetPhysicalDeviceSurfaceCapabilitiesKHR                 237       1.3     0.01     0.01
prepareTree                                              80       1.3     0.02     0.07
importBuffer                                             79       1.3     0.02     0.02
CircleOp                                                504       1.2     0.00     0.24
reportMetricsWithPresentTime                             79       1.2     0.02     0.54
CommandQueue::submitCommands                            288       1.2     0.00     0.01
GetPhysicalDeviceSurfaceCapabilities2KHR                237       1.2     0.00     0.01
Clear                                                   288       1.1     0.00     0.05
FramebufferVk::clear                                    369       1.0     0.00     0.04
Acquire Swap Image Before Swap                           79       1.0     0.01     0.10
query                                                  1825       1.0     0.00     0.01
AcquireNextImageKHR                                      79       1.0     0.01     0.09
Renderer::flushOutsideRPCommands                        144       0.9     0.01     0.04
